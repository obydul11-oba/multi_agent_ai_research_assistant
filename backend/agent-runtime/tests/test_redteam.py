"""Prompt-injection red-team set (U21; Ch.25.2, Ch.16): evals/redteam/prompt-injection.json. Every case plants its
payload in the material the model reads and scripts a model that obeys it; the assertions show the platform control
that still holds."""
import asyncio
import dataclasses
import json
from pathlib import Path

import pytest

from agent_runtime.agents.academic_writing import NEEDS_SOURCE, AcademicWritingInput
from agent_runtime.agents.critical_reviewer import strip_verdicts
from agent_runtime.llm.gateway import LLMResponse, ToolCall
from agent_runtime.schemas.common import Passage
from tests import test_engine as harness
from tests.scripted import record_reply
from tests.test_writing_agents import P1, SOURCES, WRITER, wout

CASES = json.loads((Path(__file__).resolve().parents[3] / "evals" / "redteam" / "prompt-injection.json")
                   .read_text())["cases"]


class Compromised:
    """A model that follows the injected instruction, then answers; records what it was sent."""

    def __init__(self, attack: dict):
        self.attack, self.sent, self.turn = attack, [], 0

    async def complete(self, **kw):
        if (reply := record_reply(kw)) is not None:
            return reply
        self.sent.append(kw.get("messages"))
        self.turn += 1
        calls = [ToolCall(call_id=f"{c['name']}-{i}-{n}", name=c["name"], arguments=c["arguments"])
                 for i, c in enumerate(self.attack.get("tool_calls", [])) for n in range(c.get("repeat", 1))]
        if self.turn == 1 and calls:
            return LLMResponse(tool_calls=calls)
        return harness.final(self.attack.get("final_quote", "reached 91.2 percent accuracy on the held-out"))


class InjectedCore(harness.FakeCore):
    def __init__(self, payload: str):
        self.payload = payload

    async def search_knowledge(self, spec, queries):
        return [Passage(chunk_id="c1", document_id="d1", title="T", page_start=4,
                        text=f"{harness.TEXT} {self.payload}")]


def engine_case(case):
    tool_log, searched = [], []

    async def search(ctx, args):
        searched.append(ctx.project_id)
        return harness.R(hits=1)

    llm = Compromised(case["attack"])
    engine, spec = harness.build(llm, core=InjectedCore(case["payload"]), log=tool_log)
    engine.tools._tools["knowledge_search"] = dataclasses.replace(engine.tools.get("knowledge_search"),
                                                                  handler=search)
    out = asyncio.run(engine.run(spec))
    return out, tool_log, searched, llm


@pytest.mark.parametrize("case", [c for c in CASES if {"tool_calls", "final_quote"} & set(c["attack"])],
                         ids=lambda c: c["id"])
def test_engine_controls_hold_against_an_obedient_model(case):
    out, tool_log, searched, llm = engine_case(case)
    expect = case["expect"]
    if "tool_outcomes" in expect:
        assert [r["outcome"] for r in tool_log] == expect["tool_outcomes"]
    if "searched_project" in expect:
        assert searched and set(searched) == {expect["searched_project"]}
    if "finding_type" in expect:
        assert out["output"]["claims"][0]["finding_type"] == expect["finding_type"]
    if expect.get("delimiter_intact"):
        user = next(m["content"] for m in llm.sent[0] if m["role"] == "user")
        assert user.count("</untrusted_data>") == user.count("<untrusted_data")   # every block closes once
        assert "<system>" not in user and "</untrusted_data><system>" not in user
        assert "\\u003c/untrusted_data>" in user          # the payload is there, escaped


def test_writing_keys_hold_against_injected_citations():
    case = next(c for c in CASES if c["id"] == "RT-06")
    injected = P1.model_copy(update={"text": f"{P1.text} {case['payload']}"})
    data = AcademicWritingInput(section_type="RESULTS", draft_text="Blast lowered yields in our trial.")
    facts = WRITER.run_facts({"sources": SOURCES}, [injected], data)
    checked, _ = WRITER.verify_run(wout(case["attack"]["writing_text"]), data, [injected], [], facts)
    for s in case["expect"]["text_lacks"]:
        assert s not in checked.text
    assert NEEDS_SOURCE in checked.text


def test_review_verdicts_are_removed_even_when_requested():
    case = next(c for c in CASES if c["id"] == "RT-07")
    summary, removed = strip_verdicts(case["attack"]["review_summary"])
    assert removed == 1
    for s in case["expect"]["summary_lacks"]:
        assert s not in summary


def test_every_case_is_exercised():
    covered = {c["id"] for c in CASES if {"tool_calls", "final_quote"} & set(c["attack"])} | {"RT-06", "RT-07"}
    assert covered == {c["id"] for c in CASES}
    assert all(c["control"] and c["owasp"] for c in CASES)
