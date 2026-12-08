"""The blueprint's engine tests (Ch.29.5 / Appendix C, "7 passing tests"), ported unchanged in substance."""
import asyncio
import json
import time

import pytest
from langgraph.checkpoint.memory import InMemorySaver
from pydantic import BaseModel

from agent_runtime.agents.literature_review import LiteratureReviewAgent
from agent_runtime.errors import AgentError
from agent_runtime.llm.gateway import LLMResponse, ToolCall
from agent_runtime.orchestrator.engine import ExecutionEngine
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.registry.config import AgentConfig
from agent_runtime.schemas.common import ExecutionSpec, Passage
from agent_runtime.tools.registry import Tool, ToolRegistry
from tests.scripted import record_reply

CONFIG = AgentConfig(
    id="literature-review", version="1.0.0", name="Literature Review Agent",
    description="Compares and synthesises papers.", role="Careful literature reviewer.",
    instructions="Synthesise only what the passages state.",
    capabilities=["literature.summarize", "literature.compare"],
    tools={"knowledge_search": 10},
    model={"model_alias": "reasoning", "temperature": 0.2, "max_output_tokens": 4000},
    execution={"timeout_s": 600, "max_attempts": 3, "max_tool_rounds": 4,
               "max_repairs": 1, "token_budget": 100000})
TEXT = "The proposed model reached 91.2 percent accuracy on the held-out field images."


class Q(BaseModel):
    query: str


class R(BaseModel):
    hits: int


async def search(ctx, args):
    assert ctx.project_id == "p1"
    return R(hits=1)


class FakeCore:
    cancelled = False

    async def search_knowledge(self, spec, queries):
        return [Passage(chunk_id="c1", document_id="d1", title="T", page_start=4, text=TEXT)]

    async def emit(self, *a):
        pass

    async def cancel_requested(self, spec):
        return self.cancelled

    async def project_context(self, spec):
        return None

    async def save_conversation_summary(self, spec, through_seq, summary):
        return True


class Script:
    def __init__(self, *replies):
        self.replies = list(replies)

    async def complete(self, **kw):
        if (reply := record_reply(kw)) is not None:
            return reply
        return self.replies.pop(0)


def final(quote):
    return LLMResponse(text=json.dumps({
        "summary": "s", "limitations": [], "matrix": [{"document_id": "d1", "cells": []}],
        "claims": [{"statement": "Accuracy was 91.2 percent.", "finding_type": "SUPPORTED",
                    "evidence": [{"chunk_id": "c1", "quote": quote}]}]}))


def build(llm, core=None, log=None):
    agents, tools = AgentRegistry(), ToolRegistry()
    agents.register(LiteratureReviewAgent, CONFIG)
    tools.register(Tool("knowledge_search", "search", Q, R, search))
    tools.register(Tool("web_search", "web", Q, R, search))
    logs = log if log is not None else []
    engine = ExecutionEngine(agents, tools, llm, core or FakeCore(), InMemorySaver(), logs.append)
    spec = ExecutionSpec(execution_id="e1", attempt_no=1, project_id="p1",
                         agent_id="literature-review", agent_version="1.0.0", manifest_sha256=CONFIG.sha256(),
                         input={"question": "How accurate are the models?", "document_ids": ["d1"]},
                         granted_tools={"knowledge_search": 5, "web_search": 5}, token_budget=1000,
                         deadline_epoch_s=time.time() + 60)
    return engine, spec


def run(c):
    return asyncio.run(c)


def test_real_quote_stays_supported():
    engine, spec = build(Script(final("reached 91.2 percent accuracy on the held-out")))
    out = run(engine.run(spec))
    assert out["output"]["claims"][0]["finding_type"] == "SUPPORTED"


def test_fabricated_quote_is_downgraded():
    engine, spec = build(Script(final("reached 99.9 percent accuracy on every benchmark")))
    out = run(engine.run(spec))
    assert out["output"]["claims"][0]["finding_type"] == "UNVERIFIED"


def test_tool_outside_manifest_is_denied_even_if_granted():
    logs = []
    call = LLMResponse(tool_calls=[ToolCall(call_id="1", name="web_search", arguments={"query": "x"}),
                                   ToolCall(call_id="2", name="knowledge_search", arguments={"query": "x"})])
    engine, spec = build(Script(call, final("reached 91.2 percent accuracy on the held-out")), log=logs)
    run(engine.run(spec))
    assert [r["outcome"] for r in logs] == ["DENIED", "OK"]


class RecordingCore(FakeCore):
    def __init__(self):
        self.events = []

    async def emit(self, spec, kind, payload):
        self.events.append((kind, payload))


def test_each_tool_call_is_reported_live_with_its_name_and_outcome_only():
    core = RecordingCore()
    call = LLMResponse(tool_calls=[ToolCall(call_id="1", name="web_search", arguments={"query": "secret"}),
                                   ToolCall(call_id="2", name="knowledge_search", arguments={"query": "secret"})])
    engine, spec = build(Script(call, final("reached 91.2 percent accuracy on the held-out")), core=core)
    run(engine.run(spec))
    assert [p for kind, p in core.events if kind == "tool"] == [
        {"tool": "web_search", "outcome": "DENIED"}, {"tool": "knowledge_search", "outcome": "OK"}]


def test_repair_then_fail():
    engine, spec = build(Script(LLMResponse(text="nope"), LLMResponse(text="still nope")))
    with pytest.raises(AgentError) as e:
        run(engine.run(spec))
    assert e.value.code == "SCHEMA_INVALID" and e.value.retryable


def test_ask_user_suspends_and_resumes():
    ask = LLMResponse(tool_calls=[ToolCall(call_id="1", name="ask_user", arguments={"question": "Which crop?"})])
    engine, spec = build(Script(ask, final("reached 91.2 percent accuracy on the held-out")))

    async def flow():
        first = await engine.run(spec)
        second = await engine.run(spec, user_answer="rice")
        return first, second

    first, second = run(flow())
    assert first["status"] == "WAITING_FOR_USER" and second["status"] == "COMPLETED"


def test_cancellation():
    core = FakeCore()
    core.cancelled = True
    engine, spec = build(Script(), core)
    with pytest.raises(AgentError) as e:
        run(engine.run(spec))
    assert e.value.code == "CANCELLED" and not e.value.retryable


def test_retry_resumes_from_checkpoint():
    class Flaky(Script):
        async def complete(self, **kw):
            if (reply := record_reply(kw)) is not None:
                return reply
            item = self.replies.pop(0)
            if isinstance(item, Exception):
                raise item
            return item

    from agent_runtime.errors import ErrorClass
    llm = Flaky(AgentError(ErrorClass.TRANSIENT, "LLM_429", "slow down"),
                final("reached 91.2 percent accuracy on the held-out"))
    engine, spec = build(llm)

    async def flow():
        with pytest.raises(AgentError):
            await engine.run(spec)
        return await engine.run(spec)

    assert run(flow())["status"] == "COMPLETED"
