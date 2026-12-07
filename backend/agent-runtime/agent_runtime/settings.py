"""Runtime configuration from environment variables (see docs/KEYS.md and .env.example)."""
from functools import lru_cache
from typing import Literal

from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=None, extra="ignore", case_sensitive=False)

    # ---- LLM gateway (Ch.11.1, open decision O-1) ----
    llm_provider: Literal["fake", "anthropic", "openai_compatible"] = "fake"
    llm_model_fast: str = "claude-haiku-5-5"
    llm_model_reasoning: str = "claude-opus-5-5"
    llm_effort_fast: Literal["low", "medium", "high", "xhigh", "max"] = "low"
    llm_effort_reasoning: Literal["low", "medium", "high", "xhigh", "max"] = "high"
    llm_timeout_s: float = Field(default=120.0, gt=0)          # Ch.13.3 "Single LLM call 120 s"
    llm_max_retries: int = Field(default=2, ge=0, le=2)        # Ch.13.3 "SDK-level retries limited to two"
    llm_anthropic_fallbacks: bool = True                       # server-side refusal fallbacks where supported
    anthropic_api_key: str | None = None                       # optional: the SDK also reads `ant auth login`
    llm_base_url: str | None = None                            # openai_compatible only
    llm_api_key: str | None = None                             # openai_compatible only

    # ---- Checkpoints (Ch.11.8, Ch.13.3): schema agent_rt under the rw_runtime role ----
    runtime_database_url: str | None = None

    # ---- Service identity (Ch.19.6) ----
    core_api_public_key: str | None = None                     # verifies Core -> runtime calls (iss core-api)
    runtime_service_audience: str = "agent-runtime"

    def model_for(self, alias: str) -> str:
        return {"fast": self.llm_model_fast, "reasoning": self.llm_model_reasoning}[alias]

    def effort_for(self, alias: str) -> str:
        return {"fast": self.llm_effort_fast, "reasoning": self.llm_effort_reasoning}[alias]


@lru_cache
def get_settings() -> Settings:
    return Settings()
