"""Claude via the official Anthropic Python SDK (``LLM_PROVIDER=anthropic``).

Request shape, per the current Claude API:
- ``thinking`` is omitted (current models run adaptive thinking by default); depth is set with
  ``output_config.effort`` per alias. ``temperature`` is not sent: current Claude models reject sampling parameters,
  so a manifest's temperature applies to other providers only.
- The output schema goes in ``output_config.format`` only when structured outputs can express it faithfully: every
  object in the *original* schema already closed (``additionalProperties: false``). The SDK's ``transform_schema``
  would turn a free-form dict into an empty closed object, so a handoff's ``proposed_input`` could only ever be
  ``{}``. Every agent output has such dicts, so agents get a JSON-only instruction instead; the engine validates
  with Pydantic and repairs once either way. Closed schemas (e.g. intent analysis, U08) use structured outputs.
- Each assistant turn's native content (thinking, text, tool_use blocks) is kept and sent back unchanged.
- Refusal fallbacks: on models that support it, the request goes to the beta endpoint with
  ``fallbacks="default"`` so the API reroutes a policy decline (disable with ``LLM_ANTHROPIC_FALLBACKS=false``).
- The SDK retries 429/5xx/connection errors itself (``max_retries``, at most 2 per Ch.13.3); what still fails is
  mapped to the blueprint's error classes (Ch.27.8).
"""
import copy
import json
from typing import Any

import anthropic
from anthropic.lib._parse._transform import transform_schema

from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.llm.gateway import LLMResponse, ToolCall
from agent_runtime.settings import Settings

FALLBACK_BETA = "server-side-fallback-2026-07-01"
#: Models that accept the server-side ``fallbacks`` parameter (Claude Haiku 5.5 has no server-side fallback).
FALLBACK_MODELS = {"claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5", "claude-fable-5-2", "claude-fable-5-1"}
#: Floor for max_tokens: thinking shares the output budget, and too low a cap truncates the JSON answer.
MIN_MAX_TOKENS = 16_000


def _closed(schema: Any) -> bool:
    """True if every object in the schema is closed, which structured outputs requires."""
    if isinstance(schema, dict):
        if schema.get("type") == "object" and schema.get("additionalProperties", None) is not False:
            return False
        return all(_closed(v) for v in schema.values())
    if isinstance(schema, list):
        return all(_closed(v) for v in schema)
    return True


def structured_format(schema: dict[str, Any]) -> dict[str, Any] | None:
    """``output_config.format`` for the schema, or None when structured outputs cannot express it faithfully.

    Decided on the original schema: free-form objects would be silently emptied by the transform. The transform
    then moves unsupported constraints (minLength, maxItems, ...) into descriptions; Pydantic still enforces them.
    """
    if not _closed(schema):
        return None
    return {"type": "json_schema", "schema": transform_schema(copy.deepcopy(schema))}


def to_anthropic_messages(messages: list[dict[str, Any]]) -> tuple[str, list[dict[str, Any]]]:
    """Engine messages -> (system prompt, Messages API turns). Consecutive tool results share one user turn."""
    system: list[str] = []
    out: list[dict[str, Any]] = []
    for m in messages:
        role = m["role"]
        if role == "system":
            system.append(m["content"])
        elif role == "assistant":
            if m.get("raw_content"):
                content = m["raw_content"]
            else:
                content = ([{"type": "text", "text": m["content"]}] if m.get("content") else []) + [
                    {"type": "tool_use", "id": c["call_id"], "name": c["name"], "input": c["arguments"]}
                    for c in m.get("tool_calls", [])]
            out.append({"role": "assistant", "content": content})
        elif role == "tool":
            block = {"type": "tool_result", "tool_use_id": m["call_id"], "content": m["content"]}
            if out and out[-1]["role"] == "user" and isinstance(out[-1]["content"], list) \
                    and all(b.get("type") == "tool_result" for b in out[-1]["content"]):
                out[-1]["content"].append(block)
            else:
                out.append({"role": "user", "content": [block]})
        else:
            out.append({"role": "user", "content": m["content"]})
    return "\n\n".join(system), out


def to_anthropic_tools(tools: list[dict[str, Any]]) -> list[dict[str, Any]]:
    return [{"name": t["name"], "description": t["description"], "input_schema": t["parameters"]} for t in tools]


class AnthropicGateway:
    provider = "anthropic"

    def __init__(self, settings: Settings, client: anthropic.AsyncAnthropic | None = None):
        self.settings = settings
        self.client = client or anthropic.AsyncAnthropic(
            api_key=settings.anthropic_api_key or None,  # None: the SDK resolves env / `ant auth login`
            timeout=settings.llm_timeout_s,
            max_retries=settings.llm_max_retries)

    async def complete(self, *, model_alias: str, messages: list[dict[str, Any]],
                       tools: list[dict[str, Any]], response_schema: dict[str, Any],
                       temperature: float, max_output_tokens: int) -> LLMResponse:
        model = self.settings.model_for(model_alias)
        system, turns = to_anthropic_messages(messages)
        output_config: dict[str, Any] = {"effort": self.settings.effort_for(model_alias)}
        fmt = structured_format(response_schema)
        if fmt:
            output_config["format"] = fmt
        else:
            system += ("\n\nWhen you give your final answer, reply with only one JSON object that conforms to this "
                       "JSON Schema, and no other text:\n" + json.dumps(response_schema))
        request: dict[str, Any] = {"model": model, "max_tokens": max(max_output_tokens, MIN_MAX_TOKENS),
                                   "system": system, "messages": turns, "output_config": output_config}
        if tools:
            request["tools"] = to_anthropic_tools(tools)
        try:
            if self.settings.llm_anthropic_fallbacks and model in FALLBACK_MODELS:
                response = await self.client.beta.messages.create(**request, betas=[FALLBACK_BETA],
                                                                  fallbacks="default")
            else:
                response = await self.client.messages.create(**request)
        except anthropic.RateLimitError as e:
            raise AgentError(ErrorClass.TRANSIENT, "LLM_429", "provider rate limit") from e
        except anthropic.APITimeoutError as e:
            raise AgentError(ErrorClass.TRANSIENT, "NETWORK", "provider timeout") from e
        except anthropic.APIConnectionError as e:
            raise AgentError(ErrorClass.TRANSIENT, "NETWORK", "cannot reach provider") from e
        except (anthropic.AuthenticationError, anthropic.PermissionDeniedError) as e:
            raise AgentError(ErrorClass.INTERNAL, "LLM_AUTH", "provider rejected the credentials") from e
        except anthropic.BadRequestError as e:
            raise AgentError(ErrorClass.INTERNAL, "LLM_BAD_REQUEST", str(e.message)[:300]) from e
        except anthropic.APIStatusError as e:
            if e.status_code >= 500:
                raise AgentError(ErrorClass.TRANSIENT, "LLM_5XX", f"provider error {e.status_code}") from e
            raise AgentError(ErrorClass.INTERNAL, "LLM_ERROR", f"provider error {e.status_code}") from e

        if response.stop_reason == "refusal":
            raise AgentError(ErrorClass.POLICY, "LLM_REFUSAL", "the model declined this request")
        text = "".join(b.text for b in response.content if b.type == "text")
        calls = [ToolCall(call_id=b.id, name=b.name, arguments=dict(b.input))
                 for b in response.content if b.type == "tool_use"]
        return LLMResponse(
            text=text, tool_calls=calls,
            input_tokens=response.usage.input_tokens, output_tokens=response.usage.output_tokens,
            raw_content=[b.model_dump(mode="json", exclude_none=True) for b in response.content],
            provider=self.provider, model=response.model)
