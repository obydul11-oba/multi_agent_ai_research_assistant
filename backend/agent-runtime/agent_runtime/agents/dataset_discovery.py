"""Dataset Discovery Agent schemas (blueprint Ch.12.8).

Governing rule: licence is copied from the repository record or marked UNKNOWN; not legal advice; no downloads.
"""
from pydantic import Field

from agent_runtime.agents.research_discovery import SearchLogEntry
from agent_runtime.schemas.common import AgentOutput, Strict


class DatasetDiscoveryInput(Strict):
    task_description: str = Field(min_length=10, max_length=4000)
    modalities: list[str] = Field(default_factory=list, max_length=10)   # e.g. image, text, tabular
    size_constraint: str | None = Field(default=None, max_length=500)
    licence_constraints: list[str] = Field(default_factory=list, max_length=10)


class DatasetCandidate(Strict):
    name: str
    repository: str
    identifier: str                       # DOI or repository id, as returned by the tool
    url: str | None = None
    size: str = "UNKNOWN"
    modality: str = "UNKNOWN"
    licence: str = "UNKNOWN"              # copied from the record, never inferred
    access_conditions: str = "UNKNOWN"
    suitability: str
    unknown_fields: list[str] = Field(default_factory=list)


class DatasetDiscoveryOutput(AgentOutput):
    datasets: list[DatasetCandidate]
    comparison: str
    search_log: list[SearchLogEntry] = Field(default_factory=list)
