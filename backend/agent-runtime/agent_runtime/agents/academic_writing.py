"""Academic Writing Agent schemas (blueprint Ch.12.10).

Governing rule: may cite only sources present in the project; new factual sentences without evidence are marked
[needs source] in the text itself.
"""
from enum import StrEnum

from pydantic import Field, model_validator

from agent_runtime.schemas.common import AgentOutput, Strict


class SectionType(StrEnum):
    ABSTRACT = "ABSTRACT"
    INTRODUCTION = "INTRODUCTION"
    LITERATURE_REVIEW = "LITERATURE_REVIEW"
    METHODS = "METHODS"
    RESULTS = "RESULTS"
    DISCUSSION = "DISCUSSION"
    CONCLUSION = "CONCLUSION"
    OTHER = "OTHER"


class AcademicWritingInput(Strict):
    section_type: SectionType
    draft_text: str | None = Field(default=None, max_length=50_000)
    outline: str | None = Field(default=None, max_length=10_000)
    target_style: str | None = Field(default=None, max_length=200)
    allowed_source_ids: list[str] = Field(default_factory=list, max_length=200)

    @model_validator(mode="after")
    def _draft_or_outline(self):
        if not self.draft_text and not self.outline:
            raise ValueError("either draft_text or outline is required")
        return self


class CitationLink(Strict):
    marker: str                    # the citation marker as it appears in the text
    source_id: str | None = None   # project_sources id
    finding_id: str | None = None  # research_findings id


class AcademicWritingOutput(AgentOutput):
    text: str
    change_rationale: list[str] = Field(default_factory=list)
    citation_map: list[CitationLink] = Field(default_factory=list)
    needs_source: list[str] = Field(default_factory=list)  # sentences marked [needs source]
