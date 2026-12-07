"""Research Discovery Agent schemas (blueprint Ch.12.3).

Governing rule: only records returned by a tool may appear; the model ranks and explains but never types a
bibliographic record from memory. Records are saved as CANDIDATE sources.
"""
from datetime import datetime
from enum import StrEnum

from pydantic import Field, model_validator

from agent_runtime.schemas.common import AgentOutput, Strict


class ResearchDiscoveryInput(Strict):
    query: str | None = Field(default=None, min_length=3, max_length=500)
    topic: str | None = Field(default=None, min_length=3, max_length=2000)
    from_year: int | None = Field(default=None, ge=1900, le=2100)
    to_year: int | None = Field(default=None, ge=1900, le=2100)
    include_criteria: list[str] = Field(default_factory=list, max_length=20)
    exclude_criteria: list[str] = Field(default_factory=list, max_length=20)
    max_results: int = Field(default=25, ge=1, le=100)
    open_access_only: bool = False

    @model_validator(mode="after")
    def _query_or_topic(self):
        if not self.query and not self.topic:
            raise ValueError("either query or topic is required")
        if self.from_year and self.to_year and self.from_year > self.to_year:
            raise ValueError("from_year must not be after to_year")
        return self


class AccessStatus(StrEnum):
    OPEN = "OPEN"
    CLOSED = "CLOSED"
    UNKNOWN = "UNKNOWN"


class CandidateSource(Strict):
    provider: str                       # tool provider that returned the record
    provider_record_id: str             # e.g. OpenAlex work id: proves the record came from a tool
    title: str
    authors: list[str] = Field(default_factory=list)
    year: int | None = None
    venue: str | None = None
    doi: str | None = None
    url: str | None = None
    abstract: str | None = None
    external_ids: dict[str, str] = Field(default_factory=dict)
    relevance_reason: str
    access_status: AccessStatus = AccessStatus.UNKNOWN


class SearchLogEntry(Strict):
    provider: str
    query: str
    filters: dict[str, str | int | bool] = Field(default_factory=dict)
    searched_at: datetime
    result_count: int = Field(ge=0)


class ResearchDiscoveryOutput(AgentOutput):
    candidates: list[CandidateSource]
    search_log: list[SearchLogEntry]
    excluded_count: int = Field(default=0, ge=0)
    exclusion_reasons: list[str] = Field(default_factory=list)
