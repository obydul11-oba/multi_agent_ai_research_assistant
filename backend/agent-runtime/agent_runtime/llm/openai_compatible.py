"""Any OpenAI-compatible chat endpoint, e.g. a local Ollama (``LLM_PROVIDER=openai_compatible``).

For self-hosted or other non-Claude models (assumption A-4's fallback path). Claude itself is reached through
``anthropic_provider``. Plain httpx: ``POST {LLM_BASE_URL}/chat/completions``.
Two in-call retries with jitter on 429 and 5xx (Ch.26.2); what still fails maps to the error classes (Ch.27.8).
"""
import asyncio
import json
import random
from typing import Any

import httpx

from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.llm.gateway import LLMResponse, ToolCall
from agent_runtime.settings import Settings


def to_openai_messages(messages: list[dict[str, Any]], response_schema: dict[str, Any],
                       instruct_json: bool) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    for m in messages:
        if m["role"] == "assistant":
            msg: dict[str, Any] = {"role": "assistant", "content": m.get("content") or None}
            if m.get("tool_calls"):
                msg["tool_calls"] = [{"id": c["call_id"], "type": "function",
                                      "function": {"name": c["name"], "arguments": json.dumps(c["arguments"])}}
                                     for c in m["tool_calls"]]
            out.append(msg)
        elif m["role"] == "tool":
            out.append({"role": "tool", "tool_call_id": m["call_id"], "content": m["content"]})
        else:
            out.append({"role": m["role"], "content": m["content"]})
    if instruct_json and out and out[0]["role"] == "system":
        out[0] = {**out[0], "content": out[0]["content"] + "\n\nWhen you give your final answer, reply with only "
                  "one JSON object conforming to this JSON Schema:\n" + json.dumps(response_schema)}
    return out


class OpenAICompatibleGateway:
    provider = "openai_compatible"

    def __init__(self, settings: Settings, client: httpx.AsyncClient | None = None):
        if not settings.llm_base_url:
            raise ValueError("LLM_BASE_URL is required for LLM_PROVIDER=openai_compatible")
        self.settings = settings
        headers = {"Authorization": f"Bearer {settings.llm_api_key}"} if settings.llm_api_key else {}
        self.client = client or httpx.AsyncClient(base_url=settings.llm_base_url.rstrip("/"), headers=headers,
                                                  timeout=settings.llm_timeout_s)

    async def complete(self, *, model_alias: str, messages: list[dict[str, Any]],
                       tools: list[dict[str, Any]], response_schema: dict[str, Any],
                       temperature: float, max_output_tokens: int) -> LLMResponse:
        model = self.settings.model_for(model_alias)
        body: dict[str, Any] = {
            "model": model,
            "messages": to_openai_messages(messages, response_schema, instruct_json=bool(tools)),
            "temperature": temperature,
            "max_tokens": max_output_tokens,
        }
        if tools:
            body["tools"] = [{"type": "function", "function": t} for t in tools]
        else:
            body["response_format"] = {"type": "json_schema",
                                       "json_schema": {"name": "agent_output", "schema": response_schema}}
        data = await self._post(body)
        message = data["choices"][0]["message"]
        calls = [ToolCall(call_id=c["id"], name=c["function"]["name"],
                          arguments=json.loads(c["function"].get("arguments") or "{}"))
                 for c in message.get("tool_calls") or []]
        usage = data.get("usage") or {}
        return LLMResponse(text=message.get("content") or "", tool_calls=calls,
                           input_tokens=usage.get("prompt_tokens", 0), output_tokens=usage.get("completion_tokens", 0),
                           provider=self.provider, model=data.get("model", model))

    async def _post(self, body: dict[str, Any]) -> dict[str, Any]:
        for attempt in range(self.settings.llm_max_retries + 1):
            try:
                r = await self.client.post("/chat/completions", json=body)
            except httpx.TimeoutException as e:
                error = AgentError(ErrorClass.TRANSIENT, "NETWORK", "provider timeout")
                error.__cause__ = e
            except httpx.HTTPError as e:
                error = AgentError(ErrorClass.TRANSIENT, "NETWORK", "cannot reach provider")
                error.__cause__ = e
            else:
                if r.status_code < 400:
                    return r.json()
                if r.status_code == 429:
                    error = AgentError(ErrorClass.TRANSIENT, "LLM_429", "provider rate limit")
                elif r.status_code >= 500:
                    error = AgentError(ErrorClass.TRANSIENT, "LLM_5XX", f"provider error {r.status_code}")
                else:
                    raise AgentError(ErrorClass.INTERNAL, "LLM_BAD_REQUEST", r.text[:300])
            if attempt < self.settings.llm_max_retries:
                await asyncio.sleep((0.5 * 2 ** attempt) * (1 + random.random()))
        raise error
