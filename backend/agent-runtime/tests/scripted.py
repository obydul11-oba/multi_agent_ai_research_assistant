"""Shared by the scripted-LLM tests: the per-document record calls of the Literature Review flow (U13) are answered
by the fake provider, so each script still describes only the main (synthesis) call, as in the blueprint's tests."""
import json

from agent_runtime.llm.fake import fake_output, passages_from
from agent_runtime.llm.gateway import LLMResponse


def record_reply(kw: dict) -> LLMResponse | None:
    schema = kw.get("response_schema") or {}
    if schema.get("title") != "PaperRecord":
        return None
    return LLMResponse(text=json.dumps(fake_output(schema, passages_from(kw["messages"]), kw["messages"])))
