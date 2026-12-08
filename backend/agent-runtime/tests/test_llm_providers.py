"""LLM providers against mocked transports: no network, no keys (blueprint Ch.29.6 "testing without model cost")."""
import asyncio
import json

import anthropic
import httpx
import httpx2
import pytest

from agent_runtime.agents.literature_review import LiteratureReviewOutput
from agent_runtime.catalog.manifests import AGENT_SCHEMAS
from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.llm.anthropic_provider import AnthropicGateway, structured_format, to_anthropic_messages
from agent_runtime.llm.factory import build_llm_gateway
from agent_runtime.llm.fake import FAKE_NOTICE, FakeLLMGateway, passages_from
from agent_runtime.llm.openai_compatible import OpenAICompatibleGateway
from agent_runtime.schemas.common import Passage, Strict
from agent_runtime.settings import Settings

PASSAGES = [
    Passage(chunk_id="c1", document_id="d1", title="Rice blast", page_start=4,
            text="We trained a convolutional network that reached 91.2 percent accuracy on field images."),
    Passage(chunk_id="c2", document_id="d2", title="Leaf <script>", page_start=2,
            text="Our evaluation is limited to images captured under laboratory lighting conditions."),
]


def prompt_messages() -> list[dict]:
    blob = json.dumps([p.model_dump() for p in PASSAGES]).replace("<", "\\u003c")
    return [{"role": "system", "content": "rules"},
            {"role": "user", "content": f"Task.\n\n<untrusted_data>{blob}</untrusted_data>"}]


def complete(gateway, messages=None, tools=None, schema=None, alias="reasoning"):
    return asyncio.run(gateway.complete(
        model_alias=alias, messages=messages or prompt_messages(), tools=tools or [],
        response_schema=schema or LiteratureReviewOutput.model_json_schema(), temperature=0.2,
        max_output_tokens=8000))


# ------------------------------------------------------------------ fake

@pytest.mark.parametrize("agent_id", sorted(AGENT_SCHEMAS))
def test_fake_output_is_valid_for_every_agent(agent_id):
    output_model = AGENT_SCHEMAS[agent_id][1]
    reply = complete(FakeLLMGateway(), schema=output_model.model_json_schema())
    parsed = output_model.model_validate_json(reply.text)
    assert FAKE_NOTICE in parsed.limitations
    # Quoted SUPPORTED claims; the question-hypothesis fake also restates a hypothesis as an unquoted SUPPORTED
    # claim on purpose, for the platform to fold into its HYPOTHESIS claim.
    supported = [c for c in parsed.claims if c.finding_type == "SUPPORTED" and c.evidence]
    assert len(supported) == 2
    texts = {p.chunk_id: " ".join(p.text.split()) for p in PASSAGES}
    for claim in supported:  # verbatim quotes: the evidence gate will keep them SUPPORTED
        assert claim.evidence[0].quote in texts[claim.evidence[0].chunk_id]


def test_fake_is_deterministic_and_reads_escaped_passages():
    assert complete(FakeLLMGateway()).text == complete(FakeLLMGateway()).text
    assert [p["title"] for p in passages_from(prompt_messages())] == ["Rice blast", "Leaf <script>"]
    empty = complete(FakeLLMGateway(), messages=[{"role": "user", "content": "no data"}])
    assert LiteratureReviewOutput.model_validate_json(empty.text).claims[-1].finding_type == "INTERPRETATION"


def test_factory_defaults_to_fake():
    assert isinstance(build_llm_gateway(Settings()), FakeLLMGateway)
    assert Settings().llm_provider == "fake"


# ------------------------------------------------------------------ anthropic

def anthropic_gateway(handler, **overrides) -> AnthropicGateway:
    settings = Settings(llm_provider="anthropic", **overrides)
    client = anthropic.AsyncAnthropic(
        api_key="test-key", max_retries=0,
        http_client=anthropic.DefaultAsyncHttpxClient(transport=httpx2.MockTransport(handler)))
    return AnthropicGateway(settings, client=client)


def message(content, stop_reason="end_turn", model="claude-opus-5-5"):
    return {"id": "msg_1", "type": "message", "role": "assistant", "model": model, "content": content,
            "stop_reason": stop_reason, "stop_sequence": None, "usage": {"input_tokens": 120, "output_tokens": 45}}


class Recorder:
    def __init__(self, *responses):
        self.responses, self.requests = list(responses), []

    def __call__(self, request: httpx2.Request) -> httpx2.Response:
        self.requests.append(request)
        status, body = self.responses.pop(0)
        return httpx2.Response(status, json=body)


def test_anthropic_request_shape_for_an_agent_turn():
    rec = Recorder((200, message([
        {"type": "thinking", "thinking": "", "signature": "sig-abc"},
        {"type": "text", "text": "Let me search."},
        {"type": "tool_use", "id": "tu_1", "name": "knowledge_search", "input": {"query": "rice"}}],
        stop_reason="tool_use")))
    tools = [{"name": "knowledge_search", "description": "search",
              "parameters": {"type": "object", "properties": {"query": {"type": "string"}}}}]
    reply = complete(anthropic_gateway(rec), tools=tools)

    req = rec.requests[0]
    body = json.loads(req.content)
    assert req.url.path == "/v1/messages"
    assert "server-side-fallback-2026-07-01" in req.headers["anthropic-beta"]
    assert body["fallbacks"] == "default"
    assert body["model"] == "claude-opus-5-5"
    assert "temperature" not in body and "thinking" not in body
    assert body["output_config"] == {"effort": "high"}             # agent outputs hold free-form dicts
    assert "only one JSON object" in body["system"] and body["system"].startswith("rules")
    assert body["max_tokens"] == 16000
    assert body["tools"][0]["input_schema"]["properties"]["query"]["type"] == "string"

    assert reply.text == "Let me search."
    assert reply.tool_calls[0].name == "knowledge_search" and reply.tool_calls[0].arguments == {"query": "rice"}
    assert reply.raw_content[0] == {"type": "thinking", "thinking": "", "signature": "sig-abc"}
    assert (reply.input_tokens, reply.output_tokens, reply.provider) == (120, 45, "anthropic")


def test_anthropic_replays_native_content_and_groups_tool_results():
    raw = [{"type": "thinking", "thinking": "", "signature": "sig"},
           {"type": "tool_use", "id": "a", "name": "knowledge_search", "input": {}},
           {"type": "tool_use", "id": "b", "name": "pdf_reader", "input": {}}]
    msgs = prompt_messages() + [
        {"role": "assistant", "content": "", "tool_calls": [], "raw_content": raw},
        {"role": "tool", "call_id": "a", "content": "result a"},
        {"role": "tool", "call_id": "b", "content": "result b"},
        {"role": "user", "content": "Return only JSON matching the schema."}]
    system, turns = to_anthropic_messages(msgs)
    assert system == "rules"
    assert turns[1] == {"role": "assistant", "content": raw}                     # unchanged, signature kept
    assert [b["tool_use_id"] for b in turns[2]["content"]] == ["a", "b"]           # one user turn
    assert turns[3] == {"role": "user", "content": "Return only JSON matching the schema."}


def test_anthropic_fast_alias_uses_haiku_without_fallbacks_and_closed_schemas_use_structured_output():
    class Intent(Strict):
        intent: str
        relevance: int

    rec = Recorder((200, message([{"type": "text", "text": '{"intent":"X","relevance":3}'}],
                                 model="claude-haiku-5-5")))
    complete(anthropic_gateway(rec), schema=Intent.model_json_schema(), alias="fast")
    req = rec.requests[0]
    body = json.loads(req.content)
    assert "server-side-fallback" not in req.headers.get("anthropic-beta", "") and "fallbacks" not in body
    assert body["model"] == "claude-haiku-5-5"
    assert body["output_config"]["effort"] == "low"
    assert body["output_config"]["format"]["type"] == "json_schema"
    assert structured_format(LiteratureReviewOutput.model_json_schema()) is None


@pytest.mark.parametrize("status,code,error_class", [
    (429, "LLM_429", ErrorClass.TRANSIENT),
    (529, "LLM_5XX", ErrorClass.TRANSIENT),
    (500, "LLM_5XX", ErrorClass.TRANSIENT),
    (400, "LLM_BAD_REQUEST", ErrorClass.INTERNAL),
    (401, "LLM_AUTH", ErrorClass.INTERNAL),
])
def test_anthropic_errors_map_to_blueprint_classes(status, code, error_class):
    rec = Recorder((status, {"type": "error", "error": {"type": "x", "message": "boom"}}))
    with pytest.raises(AgentError) as e:
        complete(anthropic_gateway(rec))
    assert (e.value.code, e.value.error_class) == (code, error_class)


def test_anthropic_refusal_is_a_policy_error():
    rec = Recorder((200, message([], stop_reason="refusal")))
    with pytest.raises(AgentError) as e:
        complete(anthropic_gateway(rec))
    assert e.value.code == "LLM_REFUSAL" and not e.value.retryable


def test_anthropic_fallbacks_can_be_switched_off():
    rec = Recorder((200, message([{"type": "text", "text": "{}"}])))
    complete(anthropic_gateway(rec, llm_anthropic_fallbacks=False))
    assert "server-side-fallback" not in rec.requests[0].headers.get("anthropic-beta", "")
    assert "fallbacks" not in json.loads(rec.requests[0].content)


# ------------------------------------------------------------------ openai-compatible

def openai_gateway(handler) -> OpenAICompatibleGateway:
    settings = Settings(llm_provider="openai_compatible", llm_base_url="http://local/v1",
                        llm_model_reasoning="llama3.1", llm_max_retries=2)
    return OpenAICompatibleGateway(settings, client=httpx.AsyncClient(
        base_url="http://local/v1", transport=httpx.MockTransport(handler)))


def test_openai_compatible_tool_calls_and_retry(monkeypatch):
    real_sleep = asyncio.sleep
    monkeypatch.setattr("agent_runtime.llm.openai_compatible.asyncio.sleep", lambda s: real_sleep(0))
    seen = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(json.loads(request.content))
        if len(seen) == 1:
            return httpx.Response(503, json={"error": "busy"})
        return httpx.Response(200, json={"model": "llama3.1", "usage": {"prompt_tokens": 7, "completion_tokens": 3},
                                         "choices": [{"message": {"content": None, "tool_calls": [{
                                             "id": "call_1", "type": "function",
                                             "function": {"name": "knowledge_search", "arguments": '{"query":"q"}'}}]}}]})

    tools = [{"name": "knowledge_search", "description": "s", "parameters": {"type": "object"}}]
    reply = complete(openai_gateway(handler), tools=tools)
    assert len(seen) == 2                                              # one retry after 503
    assert seen[1]["temperature"] == 0.2 and seen[1]["model"] == "llama3.1"
    assert "response_format" not in seen[1]                           # tools present: JSON by instruction
    assert reply.tool_calls[0].arguments == {"query": "q"} and reply.input_tokens == 7


def test_openai_compatible_json_schema_and_client_errors():
    def ok(request):
        body = json.loads(request.content)
        assert body["response_format"]["type"] == "json_schema"
        return httpx.Response(200, json={"choices": [{"message": {"content": "{}"}}]})

    assert complete(openai_gateway(ok)).text == "{}"
    with pytest.raises(AgentError) as e:
        complete(openai_gateway(lambda r: httpx.Response(400, json={"error": "bad"})))
    assert e.value.code == "LLM_BAD_REQUEST"
    with pytest.raises(ValueError):
        OpenAICompatibleGateway(Settings(llm_provider="openai_compatible"))
