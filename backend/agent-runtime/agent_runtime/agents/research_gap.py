"""Research Gap Analysis Agent schemas (blueprint Ch.12.5, Ch.12.12).

Governing rule: a gap is EVIDENCE_BACKED only if at least one located quote shows a stated limitation or two sources
show an inconsistency; otherwise SPECULATIVE. Coverage wording is always bounded ("not found among the N sources
examined"). Keys are snake_case like every agent payload (Ch.20.1), unlike the camelCase illustration in Ch.12.12.
"""
from enum import StrEnum

from pydantic import Field

from agent_runtime.schemas.common import AgentOutput, EvidenceRef, Strict


class ResearchGapInput(Strict):
    focus_question: str = Field(min_length=10, max_length=4000)
    document_ids: list[str] = Field(default_factory=list, max_length=30)  # empty = whole project
    use_approved_findings: bool = True
    run_external_search: bool = False


class GapType(StrEnum):
    EVALUATION = "EVALUATION"
    METHODOLOGICAL = "METHODOLOGICAL"
    DATA = "DATA"
    POPULATION = "POPULATION"
    CONTEXTUAL = "CONTEXTUAL"
    THEORETICAL = "THEORETICAL"
    INCONSISTENCY = "INCONSISTENCY"
    OTHER = "OTHER"


class GapLabel(StrEnum):
    EVIDENCE_BACKED = "EVIDENCE_BACKED"
    SPECULATIVE = "SPECULATIVE"


class Gap(Strict):
    title: str
    gap_type: GapType
    label: GapLabel
    description: str
    supporting: list[EvidenceRef] = Field(default_factory=list)
    counter_evidence: list[EvidenceRef] = Field(default_factory=list)
    coverage: str = Field(min_length=10)  # e.g. "Not found among the 8 uploaded papers. No external search was run."
    suggested_direction: str


class ResearchGapOutput(AgentOutput):
    gaps: list[Gap]
    sources_examined: int = Field(ge=0)
    external_search_run: bool = False
