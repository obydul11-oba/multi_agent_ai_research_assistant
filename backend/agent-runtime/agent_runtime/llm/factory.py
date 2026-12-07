"""Chooses the LLM provider from ``LLM_PROVIDER`` (fake | anthropic | openai_compatible)."""
from agent_runtime.llm.gateway import LLMGateway
from agent_runtime.settings import Settings


def build_llm_gateway(settings: Settings) -> LLMGateway:
    if settings.llm_provider == "fake":
        from agent_runtime.llm.fake import FakeLLMGateway
        return FakeLLMGateway()
    if settings.llm_provider == "anthropic":
        from agent_runtime.llm.anthropic_provider import AnthropicGateway
        return AnthropicGateway(settings)
    from agent_runtime.llm.openai_compatible import OpenAICompatibleGateway
    return OpenAICompatibleGateway(settings)
