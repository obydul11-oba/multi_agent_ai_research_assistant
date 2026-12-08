"""Structured output contract shared by every agent (blueprint Ch.11.6, tested in Appendix C)."""
from enum import StrEnum
from typing import Any

from pydantic import BaseModel, ConfigDict, Field


class Strict(BaseModel):
    model_config = ConfigDict(extra="forbid")


class FindingType(StrEnum):
    SUPPORTED = "SUPPORTED"
    INTERPRETATION = "INTERPRETATION"
    HYPOTHESIS = "HYPOTHESIS"
    UNVERIFIED = "UNVERIFIED"


class Passage(Strict):
    chunk_id: str
    document_id: str
    title: str
    page_start: int
    section: str | None = None
    text: str
    version_no: int | None = None          # U11: citation details and the fused retrieval score (Ch.8.2)
    page_end: int | None = None
    chunk_type: str | None = None
    score: float | None = None


class EvidenceRef(Strict):
    chunk_id: str
    quote: str = Field(min_length=20, max_length=600)


class Claim(Strict):
    statement: str = Field(min_length=5)
    finding_type: FindingType
    evidence: list[EvidenceRef] = Field(default_factory=list)


class HandoffProposal(Strict):
    needed_capability: str
    reason: str
    proposed_input: dict[str, Any] = Field(default_factory=dict)


class AgentOutput(Strict):
    """Base class of every agent output schema."""
    summary: str
    claims: list[Claim]
    limitations: list[str]
    handoffs: list[HandoffProposal] = Field(default_factory=list)


class RetrievalRequest(Strict):
    """One authorised search of an agent's retrieval plan (Ch.23.6): up to 5 queries, optionally narrowed to some of
    the execution's documents and to chunk types; the Core fuses the queries' ranks."""
    queries: list[str] = Field(min_length=1, max_length=5)
    document_ids: list[str] = Field(default_factory=list)
    chunk_types: list[str] | None = None
    limit: int = Field(default=12, ge=1, le=50)


class ExecutionSpec(Strict):
    """Returned by the Core API when a worker claims an attempt."""
    execution_id: str
    attempt_no: int
    project_id: str
    agent_id: str
    agent_version: str
    manifest_sha256: str
    input: dict[str, Any]
    granted_tools: dict[str, int]  # tool_id -> max calls
    token_budget: int
    deadline_epoch_s: float
