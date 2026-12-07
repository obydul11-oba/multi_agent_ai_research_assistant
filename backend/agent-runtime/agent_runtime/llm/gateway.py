"""LLM gateway interface (blueprint Appendix C, Ch.11.1 "LLM gateway resolves alias").

The only place that knows about provider SDKs and provider API keys. Agents name an alias (``fast`` or
``reasoning``); the deployment maps aliases to models (open decision O-1).

Additions to the tested interface, all optional so the Appendix C tests run unchanged:
``raw_content``: the provider's native assistant content, kept in the conversation so it can be sent back
unchanged on the next call (required by providers whose replies carry reasoning blocks);
``provider`` and ``model``: what actually served the call, for ``llm_usage`` accounting (Ch.17.10).
"""
from typing import Any, Protocol

from pydantic import BaseModel, Field


class ToolCall(BaseModel):
    call_id: str
    name: str
    arguments: dict[str, Any]


class LLMResponse(BaseModel):
    text: str = ""
    tool_calls: list[ToolCall] = Field(default_factory=list)
    input_tokens: int = 0
    output_tokens: int = 0
    raw_content: list[dict[str, Any]] | None = None
    provider: str | None = None
    model: str | None = None


class LLMGateway(Protocol):
    """The only place that knows about provider SDKs and provider API keys."""

    async def complete(self, *, model_alias: str, messages: list[dict[str, Any]],
                       tools: list[dict[str, Any]], response_schema: dict[str, Any],
                       temperature: float, max_output_tokens: int) -> LLMResponse: ...
