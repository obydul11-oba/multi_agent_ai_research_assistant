"""Research Discovery Agent schemas (blueprint Ch.12.3).

Governing rule: only records returned by a tool may appear; the model ranks and explains but never types a
bibliographic record from memory. Records are saved as CANDIDATE sources.
"""
import json
from datetime import UTC, datetime
from enum import StrEnum

from pydantic import BaseModel, Field, model_validator

from agent_runtime.agents.base import BaseAgent
from agent_runtime.scholarly.base import family_name, fingerprint, is_preprint, normalise_doi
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


#: Tools whose records may become candidates (Ch.12.3 governing rule).
RECORD_TOOLS = {"academic_search": "records", "citation_lookup": "records"}
BIB_FIELDS = ("title", "authors", "year", "venue", "doi", "url", "abstract", "external_ids")


def _records(tool_records: list[dict]) -> dict[tuple[str, str], dict]:
    out: dict[tuple[str, str], dict] = {}
    for r in tool_records:
        key = RECORD_TOOLS.get(r.get("tool_id", ""))
        if key and r.get("outcome") == "OK":
            for rec in (r.get("data") or {}).get(key, []):
                out.setdefault((rec["provider"], rec["provider_record_id"]), rec)
    return out


def _same_work(a: CandidateSource, b: CandidateSource) -> bool:
    if a.doi and b.doi and normalise_doi(a.doi) == normalise_doi(b.doi):
        return True
    return (fingerprint(a.title) == fingerprint(b.title) and bool(a.authors) and bool(b.authors)
            and family_name(a.authors[0]) == family_name(b.authors[0])
            and (a.year is None or b.year is None or abs(a.year - b.year) <= 2))


class ResearchDiscoveryAgent(BaseAgent):
    """Ch.12.3. The model searches with tools and ranks; the platform keeps only records a tool returned, takes
    their bibliographic fields from the tool, removes duplicates (keeping the published version of a preprint),
    applies the year, access and size limits, and writes the search log from the calls actually made."""
    input_model = ResearchDiscoveryInput
    output_model = ResearchDiscoveryOutput
    needs_passages = False

    def retrieval_queries(self, data: ResearchDiscoveryInput) -> list[str]:
        return [data.query or data.topic or ""]

    def task_prompt(self, data: ResearchDiscoveryInput) -> str:
        request = data.model_dump(exclude_none=True)
        return (
            "Find scholarly work for this request. Search with academic_search (several focused queries if useful,"
            " using the year range and open_access_only below), check identifiers with doi_validator or"
            " citation_lookup when in doubt, and look at the project's own passages to avoid what it already holds."
            " Every candidate must be a record a tool returned in this run: copy its provider and"
            " provider_record_id exactly. Give each a one-sentence relevance reason tied to the request and the"
            " criteria. Exclude records that fail the criteria and count them with reasons."
            f"\nSearch request: {json.dumps(request)}")

    def verify_tools(self, output: ResearchDiscoveryOutput, tool_records: list[dict], data: ResearchDiscoveryInput
                     ) -> tuple[ResearchDiscoveryOutput, list[str]]:
        records = _records(tool_records)
        notes: list[str] = []
        reasons: dict[str, int] = {}
        kept: list[CandidateSource] = []
        for c in output.candidates:
            rec = records.get((c.provider, c.provider_record_id))
            if rec is None:
                notes.append(f"removed a candidate no tool returned: {c.title[:60]}")
                reasons["not returned by a search tool"] = reasons.get("not returned by a search tool", 0) + 1
                continue
            access = (AccessStatus.UNKNOWN if rec.get("open_access") is None
                      else AccessStatus.OPEN if rec["open_access"] else AccessStatus.CLOSED)
            fields = {k: rec.get(k) for k in BIB_FIELDS}
            fields["external_ids"] = {**(rec.get("external_ids") or {}), rec["provider"]: rec["provider_record_id"]}
            fields["authors"] = fields["authors"] or []
            c = c.model_copy(update={**fields, "access_status": access})
            if data.from_year and c.year and c.year < data.from_year or data.to_year and c.year and c.year > data.to_year:
                reasons["outside the year range"] = reasons.get("outside the year range", 0) + 1
                continue
            if data.open_access_only and c.access_status == AccessStatus.CLOSED:
                reasons["not open access"] = reasons.get("not open access", 0) + 1
                continue
            twin = next((i for i, k in enumerate(kept) if _same_work(k, c)), None)
            if twin is None:
                kept.append(c)
                continue
            old = kept[twin]
            if is_preprint(old.doi, old.venue) and not is_preprint(c.doi, c.venue):
                kept[twin] = c
                notes.append(f"kept the published version of: {c.title[:60]}")
            reasons["duplicate (same work, or preprint of a published version)"] = reasons.get(
                "duplicate (same work, or preprint of a published version)", 0) + 1
        if len(kept) > data.max_results:
            reasons["beyond max_results"] = len(kept) - data.max_results
            kept = kept[:data.max_results]
        log = [SearchLogEntry(provider="+".join((r.get("data") or {}).get("providers_queried") or ["none"]),
                              query=str((r.get("arguments") or {}).get("query", "")),
                              filters={k: v for k, v in (r.get("arguments") or {}).items()
                                       if k != "query" and isinstance(v, (str, int, bool))},
                              searched_at=datetime.fromisoformat(r["at"]) if r.get("at") else datetime.now(UTC),
                              result_count=len((r.get("data") or {}).get("records", [])))
               for r in tool_records if r.get("tool_id") == "academic_search"]
        if len(log) != len(output.search_log):
            notes.append("search log rebuilt from the tool calls made")
        excluded = output.excluded_count + sum(reasons.values())
        exclusion = list(output.exclusion_reasons) + [f"{n} {why}" for why, n in reasons.items()]
        return output.model_copy(update={"candidates": kept, "search_log": log, "excluded_count": excluded,
                                         "exclusion_reasons": exclusion}), notes
