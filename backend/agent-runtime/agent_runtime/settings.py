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

    # ---- Intent Analyzer (Ch.8.1): must answer inside the Core's 8 s read timeout ----
    intent_timeout_s: float = Field(default=7.0, gt=0, le=8)

    # ---- Checkpoints (Ch.11.8, Ch.13.3): schema agent_rt under the rw_runtime role ----
    runtime_database_url: str | None = None

    # ---- Service identity (Ch.19.6) ----
    core_api_public_key: str | None = None                     # verifies Core -> runtime calls (iss core-api)
    runtime_service_audience: str = "agent-runtime"
    agent_runtime_private_key: str | None = None               # signs runtime -> Core calls (iss agent-runtime)

    # ---- Worker (Ch.11.10, Ch.13.3, Ch.19.7) ----
    core_api_url: str = "http://localhost:8080"
    redis_url: str = "redis://localhost:6379/0"
    worker_id: str | None = None                               # default: <hostname>-<pid>
    worker_concurrency: int = Field(default=4, ge=1, le=32)    # Ch.13.3 "Per worker process: 4"
    worker_heartbeat_s: float = Field(default=15.0, gt=0)      # leases last 60 s, renewed every 15 s
    worker_result_retry_s: float = Field(default=600.0, gt=0)  # Ch.19.7 "retry ... for up to 10 minutes"
    worker_reclaim_idle_s: float = Field(default=120.0, gt=0)  # XAUTOCLAIM entries idle this long
    command_stream: str = "rw:agent-commands"
    command_group: str = "agent-workers"
    dead_letter_stream: str = "rw:agent-commands:dead"

    # ---- Scholarly sources for academic_search, citation_lookup, doi_validator (Ch.16.2-16.3, Ch.24.4) ----
    scholarly_provider: Literal["fake", "live"] = "fake"       # live: OpenAlex, Crossref, DataCite, doi.org
    dataset_provider: Literal["fake", "live"] = "fake"         # live: DataCite, Zenodo, Hugging Face (no keys)
    openalex_api_key: str | None = None                        # optional; raises OpenAlex's free allowance
    crossref_mailto: str | None = None                         # optional contact address: Crossref polite pool
    openalex_daily_searches: int = Field(default=1000, ge=0)   # search calls per UTC day across workers

    # ---- Evidence verification (Ch.24.3-24.4): one fast-alias judge call per completed run ----
    verification_enabled: bool = True

    # ---- Embeddings (Ch.15.4, Ch.23.2) ----
    embedding_provider: Literal["fake", "bge-m3"] = "fake"
    embedding_model: str = "BAAI/bge-m3"                       # bge-m3 only; fake records "fake-hash-1024-v1"
    embedding_device: str | None = None                        # e.g. "cpu", "cuda"; default: the library's choice
    embedding_batch: int = Field(default=32, ge=1, le=256)

    # ---- Ingestion worker (Ch.22) ----
    pdf_parser: Literal["auto", "docling", "pypdf"] = "auto"   # auto: Docling when installed, else pypdf
    parser_timeout_s: float = Field(default=600.0, gt=0)       # one parse, in its sandboxed process
    parser_memory_mb: int = Field(default=0, ge=0)             # address-space limit of that process; 0 = none
    malware_scanner: Literal["none", "clamav"] = "none"
    clamd_host: str = "localhost"
    clamd_port: int = 3310
    ingest_concurrency: int = Field(default=1, ge=1, le=8)     # parsing is CPU-heavy
    ingest_progress_s: float = Field(default=30.0, gt=0)       # lease renewal; the Core's lease is 120 s
    ingest_stream: str = "rw:ingestion-commands"
    ingest_group: str = "ingestion-workers"
    ingest_dead_letter_stream: str = "rw:ingestion-commands:dead"
    # Network isolation of the parse process (Ch.25.1 "parse in sandbox without network"): namespace = a new user
    # and network namespace (unshare), refused if the host does not allow it; auto = namespace when available;
    # none = environment only. Production also runs the ingestion worker on an internal-only network (D101).
    parse_network_isolation: Literal["auto", "namespace", "none"] = "auto"

    # ---- Operations (Ch.26) ----
    log_format: Literal["text", "json"] = "text"               # json: one object per line with traceId etc.
    checkpoint_retention_days: int = Field(default=37, ge=8)   # 30 days after the latest possible terminal state
    retention_interval_s: float = Field(default=3600.0, gt=0)  # how often the agent worker prunes checkpoints
    presence_ttl_s: int = Field(default=45, ge=10)             # worker heartbeat key in Redis (Ch.26.3)
    breaker_failures: int = Field(default=5, ge=1)             # consecutive failures that open a provider circuit
    breaker_reset_s: float = Field(default=30.0, gt=0)         # how long it stays open before one trial call

    def model_for(self, alias: str) -> str:
        return {"fast": self.llm_model_fast, "reasoning": self.llm_model_reasoning}[alias]

    def effort_for(self, alias: str) -> str:
        return {"fast": self.llm_effort_fast, "reasoning": self.llm_effort_reasoning}[alias]


@lru_cache
def get_settings() -> Settings:
    return Settings()
