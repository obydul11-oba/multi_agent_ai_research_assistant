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

U13: an agent with a ``record_model`` works per document first (Ch.12.4, Ch.23.6). ``retrieve`` runs the agent's
retrieval plan (searches within each document), then an ``extract`` node reads the documents a few at a time, one
call per document, checkpointing after each batch so a retry does not read them again; the synthesis call then sees
the checked records. Passages returned by tools during the run become citable evidence too.

U14: an agent may adjust the project context (``adjust_context``) and narrow its tools for an input
(``tool_limits``). With an ``EvidenceChecker``, the ``check`` node first searches for counter-evidence to parts of the
output (``counter_searches``: one search per item, at most three new passages each, judged by the same judge), lets
the agent apply the verdicts (``apply_counter``), then runs the evidence check and a last pass (``after_check``).

U20: an agent may name a document to read whole (``full_document``: its chunks in reading order become the passages,
up to ``FULL_DOCUMENT_TOKENS``), fix JSON facts at retrieval (``run_facts``, passed to the prompt and to
``verify_run``, the last step of ``validate``), and hand references to the ``SourceVerifier`` in ``check``
(``platform_citations`` / ``apply_source_checks``).
"""
import asyncio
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
from agent_runtime.knowledge.context import assemble, fit_in_order
from agent_runtime.knowledge.summary import summarise
from agent_runtime.knowledge.verification import EvidenceChecker
from agent_runtime.llm.gateway import LLMGateway
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.schemas.common import ExecutionSpec, Passage, RetrievalRequest
from agent_runtime.tools.adapters import citable_passages
from agent_runtime.tools.registry import ToolGateway, ToolRegistry

#: Documents read concurrently by one ``extract`` step (each step is one checkpoint).
EXTRACT_BATCH = 4
#: Passages judged per item when searching for counter-evidence.
COUNTER_PER_ITEM = 3
#: Token budget of a document read whole (``full_document``); later chunks are left out with a limitation.
FULL_DOCUMENT_TOKENS = 40_000

ASK_USER = {"name": "ask_user", "description": "Ask the researcher one blocking question.",
            "parameters": {"type": "object", "properties": {"question": {"type": "string"}},
                           "required": ["question"]}}


log = logging.getLogger(__name__)


class CoreApi(Protocol):
    """Client of the Spring Boot internal API. ``lexical_only`` is true after a search that had no query vectors."""
    lexical_only: bool

    async def search_knowledge(self, spec: ExecutionSpec, queries: list[str]) -> list[Passage]: ...
    # Optional (U20): one document's chunks in reading order, as far as one read returns them.
    # async def document_passages(self, spec, document_id: str) -> list[Passage]: ...
    # Optional (U13): runs a retrieval plan; returns passages and the ids of selected documents it cannot read.
    # async def search_plan(self, spec, requests: list[RetrievalRequest]) -> tuple[list[Passage], list[str]]: ...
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
    knowledge: str
    doc_passages: dict[str, list[dict]]
    records: dict[str, dict]
    missing: list[str]
    names: dict[str, str]
    facts: dict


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
            plan = agent.retrieval_plan(data)
            whole = agent.full_document(data)
            if whole is not None:
                found = await self._whole_document(spec, whole)
                if not found:
                    raise AgentError(ErrorClass.INPUT, "NO_CONTEXT", "the document has no readable text")
            elif plan is not None:
                found, _ = await self._search_plan(spec, plan)
            else:
                found = await self.core.search_knowledge(spec, agent.retrieval_queries(data))
            if not found and agent.needs_passages:
                raise AgentError(ErrorClass.INPUT, "NO_CONTEXT", "no readable passages found")
            context, extra = agent.adjust_context(await self.core.project_context(spec), data)
            summary, through = await self._summary(spec, context)
            lexical = getattr(self.core, "lexical_only", False)
            if agent.record_model is None:
                if whole is not None:
                    ctx = assemble(context, [], summary, through, lexical)
                    kept, cut = fit_in_order(found, FULL_DOCUMENT_TOKENS)
                    ctx.passages = kept
                    ctx.manifest["chunkIds"] = [p.chunk_id for p in kept]
                    if cut:
                        last = kept[-1].page_end or kept[-1].page_start if kept else 0
                        extra = extra + [f"The document is longer than one review can read; only its text up to "
                                         f"page {last} was reviewed ({cut} later passage(s) left out)."]
                else:
                    ctx = assemble(context, found, summary, through, lexical)
                facts = agent.run_facts(context, ctx.passages, data)
                return {"passages": [p.model_dump() for p in ctx.passages], "manifest": ctx.manifest,
                        "limitations": ctx.limitations + extra, "facts": facts,
                        "messages": agent.build_messages(data, ctx.passages, ctx.block(), facts)}
            # Per document: the project knowledge goes to the synthesis call only; passages stay grouped.
            ctx = assemble(context, [], summary, through, lexical)
            by_doc: dict[str, list[dict]] = {}
            for p in found:
                by_doc.setdefault(p.document_id, []).append(p)
            doc_passages = {d: [p.model_dump() for p in agent.record_passages(ps)] for d, ps in by_doc.items()}
            names = {d.get("documentId"): d.get("filename") or d.get("documentId")
                     for d in (context or {}).get("omittedDocuments", [])}
            names |= {d: ps[0]["title"] for d, ps in doc_passages.items() if ps}
            return {"passages": [p for ps in doc_passages.values() for p in ps], "manifest": ctx.manifest,
                    "limitations": ctx.limitations + extra, "knowledge": ctx.block(), "doc_passages": doc_passages,
                    "records": {}, "missing": [], "names": names}

        async def extract(state: State) -> State:
            records, missing = dict(state.get("records", {})), list(state.get("missing", []))
            docs = agent.documents(data)
            todo = [d for d in docs if d not in records and d not in missing][:EXTRACT_BATCH]
            tokens = state.get("tokens", 0)
            await self._guard(spec, tokens)
            await self.core.emit(spec, "stage", {"name": "reading_documents", "done": len(records) + len(missing),
                                                 "total": len(docs)})
            doc_passages = state.get("doc_passages", {})
            results = await asyncio.gather(*(self._read_document(agent, spec, data, d, doc_passages.get(d, []))
                                             for d in todo))
            notes = list(state.get("notes", []))
            for d, (record, used, more) in zip(todo, results, strict=True):
                tokens += used
                notes += more
                if record is None:
                    missing.append(d)
                else:
                    records[d] = record
            out: State = {"records": records, "missing": missing, "tokens": tokens, "notes": notes}
            if all(d in records or d in missing for d in docs):
                passages = [Passage.model_validate(p) for p in state["passages"]]
                recs = [agent.record_model.model_validate(records[d]) for d in docs if d in records]
                out["messages"] = agent.synthesis_messages(data, recs, missing, passages, state.get("knowledge", ""))
                out["manifest"] = {**state.get("manifest", {}),
                                   "chunkIds": [p.chunk_id for p in passages],
                                   "documents": {"read": [d for d in docs if d in records], "missing": missing}}
            return out

        async def model(state: State) -> State:
            await self._guard(spec, state.get("tokens", 0))
            await self.core.emit(spec, "stage", {"name": "reasoning"})
            gateway = ToolGateway(self.tools, agent.tool_limits(data), spec, state.get("tool_used", {}), self.tool_log)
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
            gateway = ToolGateway(self.tools, agent.tool_limits(data), spec, state.get("tool_used", {}), self.tool_log)
            messages = list(state["messages"])
            records = list(state.get("tool_records", []))
            passages = list(state.get("passages", []))
            for call in state["pending_calls"]:
                if call["name"] == "ask_user":
                    continue
                await self._guard(spec, state["tokens"])
                at = datetime.now(UTC).isoformat()
                result = await gateway.invoke(call["call_id"], call["name"], call["arguments"])
                # Live progress shows the tool's name and outcome only, never its arguments (Ch.20.12).
                await self.core.emit(spec, "tool", {"tool": call["name"], "outcome": result.get("outcome")})
                records.append({"tool_id": call["name"], "call_id": call["call_id"], "arguments": call["arguments"],
                                "at": at,
                                "outcome": result.get("outcome"), "data": result.get("data")})
                if result.get("outcome") == "OK":
                    have = {p["chunk_id"] for p in passages}
                    passages += [p.model_dump() for p in citable_passages(call["name"], result.get("data"))
                                 if p.chunk_id not in have]
                body = json.dumps(result).replace("<", "\\u003c")
                messages.append({"role": "tool", "call_id": call["call_id"],
                                 "content": f"<untrusted_data>{body}</untrusted_data>"})
            return {"messages": messages, "tool_used": dict(gateway.used), "tool_records": records,
                    "passages": passages, "tool_rounds": state.get("tool_rounds", 0) + 1}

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
            checked, run_notes = agent.verify_run(checked, data, passages, state.get("tool_records", []),
                                                  state.get("facts", {}))
            notes = list(state.get("notes", [])) + notes + tool_notes + run_notes
            if agent.record_model is not None:
                docs = agent.documents(data)
                recs = [agent.record_model.model_validate(state["records"][d]) for d in docs
                        if d in state.get("records", {})]
                checked, more = agent.combine(checked, recs, state.get("missing", []), state.get("names", {}), data)
                notes += more
            extra = [x for x in state.get("limitations", []) if x not in checked.limitations]
            if extra:
                checked = checked.model_copy(update={"limitations": checked.limitations + extra})
            if self.checker is None and agent.counter_searches(checked, data):
                notes.append("counter-evidence search skipped: no evidence checker is configured")
            return {"output": checked.model_dump(mode="json"), "notes": notes}

        async def check(state: State) -> State:
            await self.core.emit(spec, "stage", {"name": "verifying_evidence"})
            out: State = {"evidence_checks": [], "source_checks": []}
            output, notes = state["output"], list(state.get("notes", []))
            if self.checker is not None:
                parsed = agent.output_model.model_validate(output)
                searches = agent.counter_searches(parsed, data)
                if searches:
                    parsed, more = await self._counter(agent, spec, parsed, searches)
                    notes += more
                checked, checks, more = await self.checker.check(parsed, spec.execution_id, spec.attempt_no)
                checked, last = agent.after_check(checked, data)
                output, out["evidence_checks"] = checked.model_dump(mode="json"), checks
                notes += more + last
            if self.sources is not None and output.get("candidates"):
                out["source_checks"] = await self.sources.check(output["candidates"])
            if self.sources is not None:
                parsed = agent.output_model.model_validate(output)
                refs = agent.platform_citations(parsed, data)
                if refs:
                    try:
                        checks = await self.sources.check(refs)
                    except Exception:  # verification never fails a run
                        log.warning("citation check failed for %s", spec.execution_id, exc_info=True)
                        checks = []
                        notes.append("platform citation check unavailable; references left unverified")
                    parsed, more = agent.apply_source_checks(parsed, refs, checks)
                    output = parsed.model_dump(mode="json")
                    notes += more
            return {**out, "output": output, "notes": notes}

        g = StateGraph(State)
        for name, fn in [("retrieve", retrieve), ("model", model), ("tools", run_tools),
                         ("ask", ask), ("validate", validate), ("check", check), ("extract", extract)]:
            g.add_node(name, fn)
        g.add_edge(START, "retrieve")
        if agent.record_model is None:
            g.add_edge("retrieve", "model")
        else:
            g.add_edge("retrieve", "extract")
            docs = agent.documents(data)
            g.add_conditional_edges("extract", lambda s: "model" if all(
                d in s.get("records", {}) or d in s.get("missing", []) for d in docs) else "extract",
                ["extract", "model"])
        g.add_conditional_edges("model", lambda s: "tools" if s["pending_calls"] else "validate",
                                ["tools", "validate"])
        g.add_edge("tools", "ask")
        g.add_edge("ask", "model")
        done = "check" if self.checker is not None or self.sources is not None else END
        g.add_conditional_edges("validate", lambda s: done if "output" in s else "model", [done, "model"])
        g.add_edge("check", END)
        return g.compile(checkpointer=self.checkpointer)

    async def _search_plan(self, spec: ExecutionSpec, plan: list[RetrievalRequest]
                           ) -> tuple[list[Passage], list[str]]:
        """Runs a retrieval plan through the Core, or as one plain search when the Core client has no plan support."""
        run = getattr(self.core, "search_plan", None)
        if run is not None:
            return await run(spec, plan)
        queries = list(dict.fromkeys(q for r in plan for q in r.queries))[:5]
        return await self.core.search_knowledge(spec, queries), []

    async def _whole_document(self, spec: ExecutionSpec, document_id: str) -> list[Passage]:
        """The document's chunks in reading order, or a search within it when the Core client cannot read whole
        documents."""
        read = getattr(self.core, "document_passages", None)
        if read is not None:
            return await read(spec, document_id)
        found, _ = await self._search_plan(spec, [RetrievalRequest(queries=["introduction methods results discussion"],
                                                                  document_ids=[document_id], limit=50)])
        return sorted(found, key=lambda p: p.page_start)

    async def _counter(self, agent: BaseAgent, spec: ExecutionSpec, output, searches: list
                       ) -> tuple[Any, list[str]]:
        """Searches for evidence against each item and has the judge read it (Ch.23.6 "search deliberately for
        counter-evidence"). Failures leave the output as it was, with a note: verification never fails a run."""
        try:
            results = await asyncio.gather(*(self._search_plan(spec, [req]) for _, req, _ in searches))
        except Exception:
            log.warning("counter-evidence search failed for %s", spec.execution_id, exc_info=True)
            return output, ["counter-evidence search unavailable; items left as they were"]
        items, picked = [], {}
        for (i, _, statement), (found, _) in zip(searches, results, strict=True):
            skip = agent.counter_exclude(output, i)
            for j, p in enumerate([p for p in found if p.chunk_id not in skip][:COUNTER_PER_ITEM]):
                items.append({"claim_index": i, "evidence_index": j, "statement": statement, "quote": p.text[:600]})
                picked[(i, j)] = p
        if not items:
            return output, []
        try:
            judged = await self.checker.judge(items, spec.execution_id, spec.attempt_no)
        except Exception:
            log.warning("counter-evidence judge failed for %s", spec.execution_id, exc_info=True)
            return output, ["counter-evidence check unavailable; items left as they were"]
        found_by_item: dict[int, list[tuple[Passage, str]]] = {}
        for (i, j), p in picked.items():
            found_by_item.setdefault(i, []).append((p, judged.get((i, j), "UNCHECKED")))
        return agent.apply_counter(output, found_by_item)

    async def _read_document(self, agent: BaseAgent, spec: ExecutionSpec, data, document_id: str,
                             raw: list[dict]) -> tuple[dict | None, int, list[str]]:
        """One extraction call for one document (Ch.12.4 "per document first"); one repair; None when unreadable."""
        if not raw:
            return None, 0, [f"{document_id}: no readable passages"]
        passages = [Passage.model_validate(p) for p in raw]
        cfg, model_cls = agent.config, agent.record_model
        messages, used = agent.record_messages(data, document_id, passages), 0
        for attempt in range(cfg.execution.max_repairs + 1):
            started = time.monotonic()
            reply = await self.llm.complete(
                model_alias=cfg.model.model_alias, messages=messages, tools=[],
                response_schema=model_cls.model_json_schema(), temperature=cfg.model.temperature,
                max_output_tokens=min(cfg.model.max_output_tokens, 3000))
            used += reply.input_tokens + reply.output_tokens
            self.usage_log({"execution_id": spec.execution_id, "attempt_no": spec.attempt_no,
                            "purpose": "agent", "provider": reply.provider, "model": reply.model,
                            "input_tokens": reply.input_tokens, "output_tokens": reply.output_tokens,
                            "latency_ms": int((time.monotonic() - started) * 1000)})
            try:
                record = model_cls.model_validate_json(reply.text)
            except ValidationError as exc:
                messages = messages + [{"role": "assistant", "content": reply.text},
                                       {"role": "user", "content": "Return only JSON matching the schema. Errors: "
                                        + json.dumps(exc.errors(include_url=False, include_context=False,
                                                                include_input=False))[:1500]}]
                continue
            if getattr(record, "document_id", document_id) != document_id:
                record = record.model_copy(update={"document_id": document_id})
            checked, notes = agent.check_record(record, passages, data)
            return checked.model_dump(mode="json"), used, notes
        return None, used, [f"{document_id}: the record did not match its schema after {attempt + 1} tries"]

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
        steps = len(agent.documents(data)) // EXTRACT_BATCH + 1 if agent.record_model is not None else 0
        config = {"configurable": {"thread_id": spec.execution_id}, "recursion_limit": 60 + steps}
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
