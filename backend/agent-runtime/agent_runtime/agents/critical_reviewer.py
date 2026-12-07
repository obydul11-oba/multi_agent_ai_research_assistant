"""Critical Research Reviewer Agent schemas (blueprint Ch.12.11).

Governing rule: each issue points to a location in the reviewed text; no accept/reject verdict as if peer review.
"""
from enum import StrEnum

from pydantic import Field, model_validator

from agent_runtime.schemas.common import AgentOutput, EvidenceRef, Strict


class CriticalReviewerInput(Strict):
    document_id: str | None = None
    draft_text: str | None = Field(default=None, max_length=100_000)
    review_focus: list[str] = Field(default_factory=list, max_length=20)
    venue_type: str | None = Field(default=None, max_length=200)

    @model_validator(mode="after")
    def _document_or_draft(self):
        if not self.document_id and not self.draft_text:
            raise ValueError("either document_id or draft_text is required")
        return self


class IssueSeverity(StrEnum):
    MAJOR = "MAJOR"
    MINOR = "MINOR"
    SUGGESTION = "SUGGESTION"


class Location(Strict):
    page: int | None = Field(default=None, ge=1)
    section: str | None = None
    quote: str = Field(min_length=5, max_length=600)  # the passage the issue is about


class ReviewIssue(Strict):
    severity: IssueSeverity
    location: Location
    explanation: str
    evidence: list[EvidenceRef] = Field(default_factory=list)
    suggestion: str


class CitationStatus(StrEnum):
    VERIFIED = "VERIFIED"
    MISMATCH = "MISMATCH"
    NOT_FOUND = "NOT_FOUND"
    RETRACTED = "RETRACTED"
    UNVERIFIED = "UNVERIFIED"


class CitationCheck(Strict):
    reference: str
    doi: str | None = None
    status: CitationStatus
    note: str | None = None


class CriticalReviewerOutput(AgentOutput):
    issues: list[ReviewIssue]
    unsupported_claims: list[str] = Field(default_factory=list)
    citation_checks: list[CitationCheck] = Field(default_factory=list)
