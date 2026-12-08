"""Dataset Discovery Agent (blueprint Ch.12.8).

Governing rule: licence is copied from the repository record or marked UNKNOWN; not legal advice; no downloads.

What the platform enforces, whatever the model writes:

- a candidate must be a record a ``dataset_search`` call returned in this run (matched on repository and
  identifier); anything else is removed;
- name, URL, licence, size, modality and access conditions are copied from that record; a field the record does not
  state is ``UNKNOWN`` and listed in ``unknown_fields``. The model's own words are kept only for suitability;
- the person's licence and modality constraints are checked against the copied values (``constraint_notes``); an
  unknown licence is never assumed to meet a constraint;
- the search log is rebuilt from the calls actually made, and failed repositories are stated as a limitation.
"""
import json
from datetime import UTC, datetime

from pydantic import Field

from agent_runtime.agents.base import BaseAgent
from agent_runtime.agents.research_discovery import SearchLogEntry
from agent_runtime.schemas.common import AgentOutput, Strict

UNKNOWN = "UNKNOWN"
COPIED = ("url", "licence", "size", "modality", "access_conditions")
LICENCE_DISCLAIMER = ("Licence and access details are copied from the repository records, not interpreted; this is "
                      "not legal advice. Check the terms on the repository before using a dataset.")
NO_DATASETS = "No dataset returned by the searches matched the request."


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
    size: str = UNKNOWN
    modality: str = UNKNOWN
    licence: str = UNKNOWN                # copied from the record, never inferred
    access_conditions: str = UNKNOWN
    suitability: str
    unknown_fields: list[str] = Field(default_factory=list)
    constraint_notes: list[str] = Field(default_factory=list)   # set by the platform


class DatasetDiscoveryOutput(AgentOutput):
    datasets: list[DatasetCandidate]
    comparison: str
    search_log: list[SearchLogEntry] = Field(default_factory=list)


def _key(repository: str, identifier: str) -> tuple[str, str]:
    return repository.strip().lower(), identifier.strip().lower()


def _records(tool_records: list[dict]) -> dict[tuple[str, str], dict]:
    out = {}
    for r in tool_records:
        if r.get("tool_id") == "dataset_search" and r.get("outcome") == "OK":
            for rec in (r.get("data") or {}).get("datasets", []):
                out.setdefault(_key(rec["repository"], rec["identifier"]), rec)
    return out


def constraint_notes(c: DatasetCandidate, data: DatasetDiscoveryInput) -> list[str]:
    notes = []
    if data.licence_constraints:
        wanted = ", ".join(data.licence_constraints)
        if c.licence == UNKNOWN:
            notes.append(f"Licence unknown: cannot confirm it is among the requested licences ({wanted}).")
        elif not any(w.lower() in c.licence.lower() for w in data.licence_constraints):
            notes.append(f"Licence {c.licence} is not among the requested licences ({wanted}).")
    if data.modalities:
        wanted = ", ".join(data.modalities)
        if c.modality == UNKNOWN:
            notes.append(f"Modality unknown: cannot confirm it is {wanted}.")
        elif not any(m.lower() in c.modality.lower() for m in data.modalities):
            notes.append(f"Modality {c.modality} is not among the requested modalities ({wanted}).")
    if c.access_conditions != UNKNOWN and c.access_conditions.lower() not in ("open", "openaccess"):
        notes.append(f"Access is not open: {c.access_conditions}.")
    return notes


class DatasetDiscoveryAgent(BaseAgent):
    input_model = DatasetDiscoveryInput
    output_model = DatasetDiscoveryOutput
    #: Works from repository searches; project documents are optional context.
    needs_passages = False

    def retrieval_queries(self, data: DatasetDiscoveryInput) -> list[str]:
        return [data.task_description[:500], f"{data.task_description[:300]} dataset benchmark data collection"]

    def task_prompt(self, data: DatasetDiscoveryInput) -> str:
        request = {"task": data.task_description, "modalities": data.modalities,
                   "size_constraint": data.size_constraint, "licence_constraints": data.licence_constraints}
        return (
            f"Dataset request: {json.dumps(request)}\n"
            "Search dataset repositories with dataset_search (several focused queries are better than one broad"
            " one). List as candidates only datasets a search returned, with repository and identifier copied"
            " exactly. Copy licence, size, modality and access conditions from the record; write UNKNOWN when the"
            " record does not state them and list those fields in unknown_fields. Never infer a licence. For each"
            " candidate explain its suitability for the task, then compare the candidates. Licence terms are not"
            " legal advice; do not download data.")

    def verify_tools(self, output: DatasetDiscoveryOutput, tool_records: list[dict], data: DatasetDiscoveryInput
                     ) -> tuple[DatasetDiscoveryOutput, list[str]]:
        records = _records(tool_records)
        notes: list[str] = []
        kept: list[DatasetCandidate] = []
        seen: set[tuple[str, str]] = set()
        for c in output.datasets:
            k = _key(c.repository, c.identifier)
            rec = records.get(k)
            if rec is None:
                notes.append(f"removed a dataset no search returned: {c.name[:60]}")
                continue
            if k in seen:
                notes.append(f"removed a duplicate: {c.name[:60]}")
                continue
            seen.add(k)
            fields = {f: rec.get(f) or UNKNOWN for f in COPIED}
            fields["url"] = rec.get("url")
            unknown = [f for f in COPIED if f != "url" and fields[f] == UNKNOWN]
            changed = [f for f in COPIED if f != "url" and getattr(c, f) != fields[f]]
            if changed:
                notes.append(f"copied {', '.join(changed)} from the record: {c.name[:60]}")
            c = c.model_copy(update={**fields, "name": rec.get("name") or c.name, "repository": rec["repository"],
                                     "identifier": rec["identifier"], "unknown_fields": unknown})
            kept.append(c.model_copy(update={"constraint_notes": constraint_notes(c, data)}))
        limitations = list(output.limitations)
        failed = sorted({f for r in tool_records if r.get("tool_id") == "dataset_search"
                         for f in (r.get("data") or {}).get("repositories_failed", [])})
        if failed:
            limitations.append(f"These repositories could not be searched: {', '.join(failed)}.")
        if not kept and NO_DATASETS not in limitations:
            limitations.append(NO_DATASETS)
        if LICENCE_DISCLAIMER not in limitations:
            limitations.append(LICENCE_DISCLAIMER)
        log = [SearchLogEntry(provider="+".join((r.get("data") or {}).get("repositories_queried") or ["none"]),
                              query=str((r.get("arguments") or {}).get("query", "")),
                              filters={k: v for k, v in (r.get("arguments") or {}).items()
                                       if k != "query" and isinstance(v, (str, int, bool))},
                              searched_at=datetime.fromisoformat(r["at"]) if r.get("at") else datetime.now(UTC),
                              result_count=len((r.get("data") or {}).get("datasets", [])))
               for r in tool_records if r.get("tool_id") == "dataset_search" and r.get("outcome") == "OK"]
        return output.model_copy(update={"datasets": kept, "search_log": log, "limitations": limitations}), notes
