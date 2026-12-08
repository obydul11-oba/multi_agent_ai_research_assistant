"""Execution engine (blueprint Ch.11.2, Ch.11.8; tested in Appendix C).

Resolves the agent, validates input, builds a per-execution LangGraph graph, and either starts, resumes from a
checkpoint (retry after a failure), or resumes from a user answer (WAITING_FOR_USER).

Additions to the tested code, both additive:
- an assistant message keeps the provider's native content (``raw_content``) so it can be sent back unchanged;
- ``usage_log`` receives one record per LLM call for ``llm_usage`` accounting (Ch.13.1 step 8);
- a completed result also lists the chunk ids given to the model (``context_chunk_ids``, the context manifest).

U11 (Phase 5): ``retrieve`` also reads the project's knowledge from the Core (header, notes, approved findings and
outputs, conversation), folds older messages into the rolling summary, and fits everything to the Ch.8.2 budgets;
the result carries the full ``context_manifest``. With an ``EvidenceChecker`` a ``check`` node runs after
``validate``: entailment and numeric verdicts per quote (Ch.24.3-24.4), returned as ``evidence_checks``.

U12: every tool call is recorded (``tool_records``) so an agent can check its output against what the tools really
returned (``BaseAgent.verify_tools``); agents that work from tools may run without project passages; and with a
``SourceVerifier`` the ``check`` node also verifies every candidate source (Ch.24.4), returned as ``source_checks``.
"""
from datetime import UTC, datetime
import logging
import json
import time
from typing import Any, Protocol, TypedDict

from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph
from langgraph.types import Command, interrupt
from pydantic import ValidationError

from agent_runtime.agents.base import BaseAgent
from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.knowledge.context import assemble
from agent_runtime.knowledge.summary import summarise
from agent_runtime.knowledge.verification import EvidenceChecker
from agent_runtime.llm.gateway import LLMGateway
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.schemas.common import ExecutionSpec, Passage
from agent_runtime.tools.registry import ToolGateway, ToolRegistry

ASK_USER = {"name": "ask_user", "description": "Ask the researcher one blocking question.",
            "parameters": {"type": "object", "properties": {"question": {"type": "string"}},
                           "required": ["question"]}}


log = logging.getLogger(__name__)


class CoreApi(Protocol):
    """Client of the Spring Boot internal API. ``lexical_only`` is true after a search that had no query vectors."""
    lexical_only: bool

    async def search_knowledge(self, spec: ExecutionSpec, queries: list[str]) -> list[Passage]: ...
    async def project_context(self, spec: ExecutionSpec) -> dict | None: ...
    async def save_conversation_summary(self, spec: ExecutionSpec, through_seq: int, summary: str) -> bool: ...
    async def emit(self, spec: ExecutionSpec, event_type: str, payload: dict) -> None: ...
    async def cancel_requested(self, spec: ExecutionSpec) -> bool: ...


class State(TypedDict, total=False):
    messages: list[dict]
    passages: list[dict]
    pending_calls: list[dict]
    tool_used: dict[str, int]
    tool_rounds: int
    repairs: int
    tokens: int
    output: dict
    notes: list[str]
    manifest: dict
    limitations: list[str]
    evidence_checks: list[dict]
    tool_records: list[dict]
    source_checks: list[dict]


class ExecutionEngine:
    def __init__(self, agents: AgentRegistry, tools: ToolRegistry, llm: LLMGateway,
                 core: CoreApi, checkpointer: BaseCheckpointSaver, tool_log=lambda r: None,
                 usage_log=lambda r: None, checker: EvidenceChecker | None = None, sources: Any = None):
        self.agents, self.tools, self.llm = agents, tools, llm
        self.core, self.checkpointer, self.tool_log = core, checkpointer, tool_log
        self.usage_log, self.checker, self.sources = usage_log, checker, sources

    async def _guard(self, spec: ExecutionSpec, tokens: int) -> None:
        if await self.core.cancel_requested(spec):
            raise AgentError(ErrorClass.POLICY, "CANCELLED", "cancel requested")
        if time.time() > spec.deadline_epoch_s:
            raise AgentError(ErrorClass.POLICY, "DEADLINE_EXCEEDED", "deadline passed")
        if tokens >= spec.token_budget:
            raise AgentError(ErrorClass.POLICY, "TOKEN_BUDGET_EXCEEDED", "budget spent")

    def _graph(self, agent: BaseAgent, spec: ExecutionSpec, data):
        cfg = agent.config

        async def retrieve(state: State) -> State:
            await self._guard(spec, 0)
            await self.core.emit(spec, "stage", {"name": "retrieving_context"})
            found = await self.core.search_knowledge(spec, agent.retrieval_queries(data))
            if not found and agent.needs_passages:
                raise AgentError(ErrorClass.INPUT, "NO_CONTEXT", "no readable passages found")
            context = await self.core.project_context(spec)
            summary, through = await self._summary(spec, context)
            ctx = assemble(context, found, summary, through, getattr(self.core, "lexical_only", False))
            return {"passages": [p.model_dump() for p in ctx.passages], "manifest": ctx.manifest,
                    "limitations": ctx.limitations,
                    "messages": agent.build_messages(data, ctx.passages, ctx.block())}

        async def model(state: State) -> State:
            await self._guard(spec, state.get("tokens", 0))
            await self.core.emit(spec, "stage", {"name": "reasoning"})
            gateway = ToolGateway(self.tools, cfg.tools, spec, state.get("tool_used", {}), self.tool_log)
            offer = state.get("tool_rounds", 0) < cfg.execution.max_tool_rounds
            started = time.monotonic()
            reply = await self.llm.complete(
                model_alias=cfg.model.model_alias, messages=state["messages"],
                tools=(gateway.schemas() + [ASK_USER]) if offer else [],
                response_schema=agent.output_model.model_json_schema(),
                temperature=cfg.model.temperature,
                max_output_tokens=cfg.model.max_output_tokens)
            self.usage_log({"execution_id": spec.execution_id, "attempt_no": spec.attempt_no,
                            "purpose": "agent", "provider": reply.provider, "model": reply.model,
                            "input_tokens": reply.input_tokens, "output_tokens": reply.output_tokens,
                            "latency_ms": int((time.monotonic() - started) * 1000)})
            calls = [c.model_dump() for c in reply.tool_calls] if offer else []
            msg: dict[str, Any] = {"role": "assistant", "content": reply.text}
            if calls:
                msg["tool_calls"] = calls
            if reply.raw_content:
                msg["raw_content"] = reply.raw_content
            return {"messages": state["messages"] + [msg], "pending_calls": calls,
                    "tokens": state.get("tokens", 0) + reply.input_tokens + reply.output_tokens}

        async def run_tools(state: State) -> State:
            gateway = ToolGateway(self.tools, cfg.tools, spec, state.get("tool_used", {}), self.tool_log)
            messages = list(state["messages"])
            records = list(state.get("tool_records", []))
            for call in state["pending_calls"]:
                if call["name"] == "ask_user":
                    continue
                await self._guard(spec, state["tokens"])
                at = datetime.now(UTC).isoformat()
                result = await gateway.invoke(call["call_id"], call["name"], call["arguments"])
                records.append({"tool_id": call["name"], "arguments": call["arguments"], "at": at,
                                "outcome": result.get("outcome"), "data": result.get("data")})
                body = json.dumps(result).replace("<", "\\u003c")
                messages.append({"role": "tool", "call_id": call["call_id"],
                                 "content": f"<untrusted_data>{body}</untrusted_data>"})
            return {"messages": messages, "tool_used": dict(gateway.used), "tool_records": records,
                    "tool_rounds": state.get("tool_rounds", 0) + 1}

        def ask(state: State) -> State:
            # A resumed node re-runs from its first line: keep it free of side effects.
            messages = list(state["messages"])
            for call in state["pending_calls"]:
                if call["name"] == "ask_user":
                    answer = interrupt({"question": call["arguments"].get("question", "")})
                    messages.append({"role": "tool", "call_id": call["call_id"],
                                     "content": f"Researcher answered: {answer}"})
            return {"messages": messages, "pending_calls": []}

        async def validate(state: State) -> State:
            try:
                parsed = agent.output_model.model_validate_json(state["messages"][-1]["content"])
            except ValidationError as exc:
                if state.get("repairs", 0) >= cfg.execution.max_repairs:
                    raise AgentError(ErrorClass.OUTPUT, "SCHEMA_INVALID", str(exc)[:500]) from exc
                fix = {"role": "user", "content":
                       "Return only JSON matching the schema. Errors: "
                       + json.dumps(exc.errors(include_url=False, include_context=False,
                                               include_input=False))[:1500]}
                return {"messages": state["messages"] + [fix], "repairs": state.get("repairs", 0) + 1}
            passages = [Passage.model_validate(p) for p in state["passages"]]
            checked, notes = agent.verify(parsed, passages)
            checked, tool_notes = agent.verify_tools(checked, state.get("tool_records", []), data)
            notes = notes + tool_notes
            extra = [x for x in state.get("limitations", []) if x not in checked.limitations]
            if extra:
                checked = checked.model_copy(update={"limitations": checked.limitations + extra})
            return {"output": checked.model_dump(mode="json"), "notes": notes}

        async def check(state: State) -> State:
            await self.core.emit(spec, "stage", {"name": "verifying_evidence"})
            out: State = {"evidence_checks": [], "source_checks": []}
            output, notes = state["output"], list(state.get("notes", []))
            if self.checker is not None:
                parsed = agent.output_model.model_validate(output)
                checked, checks, more = await self.checker.check(parsed, spec.execution_id, spec.attempt_no)
                output, out["evidence_checks"] = checked.model_dump(mode="json"), checks
                notes += more
            if self.sources is not None and output.get("candidates"):
                out["source_checks"] = await self.sources.check(output["candidates"])
            return {**out, "output": output, "notes": notes}

        g = StateGraph(State)
        for name, fn in [("retrieve", retrieve), ("model", model), ("tools", run_tools),
                         ("ask", ask), ("validate", validate), ("check", check)]:
            g.add_node(name, fn)
        g.add_edge(START, "retrieve")
        g.add_edge("retrieve", "model")
        g.add_conditional_edges("model", lambda s: "tools" if s["pending_calls"] else "validate",
                                ["tools", "validate"])
        g.add_edge("tools", "ask")
        g.add_edge("ask", "model")
        done = "check" if self.checker is not None or self.sources is not None else END
        g.add_conditional_edges("validate", lambda s: done if "output" in s else "model", [done, "model"])
        g.add_edge("check", END)
        return g.compile(checkpointer=self.checkpointer)

    async def _summary(self, spec: ExecutionSpec, context: dict | None) -> tuple[str | None, int | None]:
        """Folds messages older than the recent ones into the rolling summary and stores it (Ch.8.2)."""
        conv = (context or {}).get("conversation") or {}
        pending = conv.get("pending") or []
        if not pending:
            return None, None
        try:
            text = await summarise(self.llm, conv.get("summary") or "", pending, self.usage_log,
                                   spec.execution_id, spec.attempt_no)
        except Exception:
            log.warning("conversation summary failed for %s; keeping the old one", spec.execution_id, exc_info=True)
            return None, None
        through = max(int(m.get("seq", 0)) for m in pending)
        await self.core.save_conversation_summary(spec, through, text)
        return text, through

    async def run(self, spec: ExecutionSpec, user_answer: str | None = None) -> dict:
        agent = self.agents.resolve(spec.agent_id, spec.agent_version, spec.manifest_sha256)
        try:
            data = agent.input_model.model_validate(spec.input)
        except ValidationError as exc:
            raise AgentError(ErrorClass.INPUT, "INPUT_INVALID", str(exc)[:500]) from exc
        graph = self._graph(agent, spec, data)
        config = {"configurable": {"thread_id": spec.execution_id}, "recursion_limit": 60}
        snapshot = await graph.aget_state(config)
        if user_answer is not None and snapshot.interrupts:
            start: Any = Command(resume=user_answer)
        elif snapshot.next:
            start = None  # retry: continue from last checkpoint
        else:
            start = {"tool_rounds": 0, "repairs": 0, "tokens": 0}
        result = await graph.ainvoke(start, config)
        if result.get("__interrupt__"):
            return {"status": "WAITING_FOR_USER", "question": result["__interrupt__"][0].value}
        return {"status": "COMPLETED", "output": result["output"],
                "validation_notes": result["notes"], "tokens": result["tokens"],
                "context_chunk_ids": [p["chunk_id"] for p in result.get("passages", [])],
                "context_manifest": result.get("manifest") or {},
                "evidence_checks": result.get("evidence_checks", []),
                "source_checks": result.get("source_checks", [])}
