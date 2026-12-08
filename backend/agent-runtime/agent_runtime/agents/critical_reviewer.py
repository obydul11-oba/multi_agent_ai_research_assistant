"""Critical Research Reviewer Agent (blueprint Ch.12.11).

Governing rule: each issue points to a location in the reviewed text; no accept or reject verdict as if it were peer
review.

The reviewed text is a pasted draft or one project document, read whole in reading order (``full_document``). What
the platform enforces after the run, whatever the model wrote (D94):

- an issue or unsupported claim whose quote is not found in the reviewed text is removed (Ch.12.11 failure mode
  "false criticisms"); for a document, page and section come from the passage that holds the quote;
- sentences that give a publication verdict (A109) are removed from the summary and the strengths, and a fixed
  limitation says the review is feedback, not a peer-review decision;
- harsh wording in an issue (A109) is flagged ``HARSH_WORDING`` for the person, not rewritten;
- ``citation_checks`` carry a status only when a citation tool checked them in this run; every DOI in the reviewed
  text that no tool checked is verified by the platform (Ch.24.4-24.5) when a source verifier is configured, else
  reported as not checked;
- a reviewed draft with issues gets a proposal to revise it with the Academic Writing Agent.
"""
import json
import re
from enum import StrEnum

from pydantic import Field, model_validator

from agent_runtime.agents.base import BaseAgent, normalise
from agent_runtime.schemas.common import AgentOutput, EvidenceRef, HandoffProposal, Passage, Strict


class CriticalReviewerInput(Strict):
    document_id: str | None = None
    draft_text: str | None = Field(default=None, max_length=100_000)
    review_focus: list[str] = Field(default_factory=list, max_length=20)
    venue_type: str | None = Field(default=None, max_length=200)

    @model_validator(mode="after")
    def _document_or_draft(self):
        if not self.document_id and not (self.draft_text or "").strip():
            raise ValueError("either document_id or draft_text is required")
        if self.document_id and (self.draft_text or "").strip():
            raise ValueError("give either document_id or draft_text, not both")
        return self


class IssueSeverity(StrEnum):
    MAJOR = "MAJOR"
    MINOR = "MINOR"
    SUGGESTION = "SUGGESTION"


class IssueCategory(StrEnum):
    ARGUMENT = "ARGUMENT"
    EVIDENCE = "EVIDENCE"
    METHOD = "METHOD"
    CONSISTENCY = "CONSISTENCY"
    LIMITATION = "LIMITATION"
    CITATION = "CITATION"
    CLARITY = "CLARITY"
    OTHER = "OTHER"


class IssueFlag(StrEnum):
    HARSH_WORDING = "HARSH_WORDING"


class Location(Strict):
    page: int | None = Field(default=None, ge=1)
    section: str | None = None
    quote: str = Field(min_length=5, max_length=600)  # the passage the issue is about, verbatim


class ReviewIssue(Strict):
    severity: IssueSeverity
    category: IssueCategory = IssueCategory.OTHER
    location: Location
    explanation: str = Field(min_length=20)
    evidence: list[EvidenceRef] = Field(default_factory=list)
    suggestion: str = Field(min_length=20)
    flags: list[IssueFlag] = Field(default_factory=list)   # set by the platform only


class UnsupportedClaim(Strict):
    quote: str = Field(min_length=5, max_length=600)
    page: int | None = Field(default=None, ge=1)
    reason: str = Field(min_length=10)


class CitationStatus(StrEnum):
    VERIFIED = "VERIFIED"
    MISMATCH = "MISMATCH"
    NOT_FOUND = "NOT_FOUND"
    RETRACTED = "RETRACTED"
    UNVERIFIED = "UNVERIFIED"


class CheckedBy(StrEnum):
    TOOL = "TOOL"
    PLATFORM = "PLATFORM"
    NOT_CHECKED = "NOT_CHECKED"


class CitationCheck(Strict):
    reference: str
    doi: str | None = None
    status: CitationStatus
    checked_by: CheckedBy = CheckedBy.NOT_CHECKED
    registry: str | None = None
    note: str | None = None


class CriticalReviewerOutput(AgentOutput):
    strengths: list[str] = Field(default_factory=list)
    issues: list[ReviewIssue]
    unsupported_claims: list[UnsupportedClaim] = Field(default_factory=list)
    citation_checks: list[CitationCheck] = Field(default_factory=list)


NOT_A_DECISION = ("This review is feedback to improve the work; it is not a peer-review decision and does not say "
                  "whether the work should be accepted or rejected.")
REMOVED_UNLOCATED = ("{n} issue(s) or claim(s) were removed because the text they quote was not found in the reviewed "
                     "text.")
NO_ISSUES = "No issue was found at a located position; this does not mean the text has none."
MAX_PLATFORM_DOIS = 50

#: A publication verdict (A109): the review must not read as an editor's decision.
_VERDICT = re.compile(
    r"\b(recommend(?:ation|ed|s)?\W+(?:\w+\W+){0,4}?(?:accept\w*|reject\w*|publication|major revisions?|"
    r"minor revisions?)|(?:accept|reject)(?:ed|ance|ion)?\W+(?:\w+\W+){0,2}?(?:for publication|the (?:paper|"
    r"manuscript|submission|article))|(?:major|minor) revisions?|(?:not )?publishable|ready for publication|"
    r"should (?:not )?be (?:published|accepted|rejected)|desk[- ]reject\w*)\b", re.I)
#: Harsh wording (A109): flagged, never rewritten.
_HARSH = re.compile(r"\b(terrible|awful|nonsense|nonsensical|worthless|useless|sloppy|incompetent\w*|stupid|"
                    r"garbage|rubbish|ridiculous|lazy|laughable|absurd|pathetic|amateurish|careless)\b", re.I)
_SENTENCE = re.compile(r"[^.!?]+(?:[.!?]+|$)")
_DOI = re.compile(r"\b10\.\d{4,9}/[^\s\"<>\])},;]*[^\s\"<>\])},;.]", re.I)
_DOI_PREFIX = re.compile(r"(?i)^(https?://(dx\.)?doi\.org/|doi:\s*)")


def doi_key(doi: str | None) -> str | None:
    if not doi:
        return None
    return _DOI_PREFIX.sub("", doi.strip()).rstrip(".,;").lower() or None


def strip_verdicts(text: str) -> tuple[str, int]:
    """Removes sentences that give a publication verdict; returns the text and how many were removed."""
    kept, removed = [], 0
    for m in _SENTENCE.finditer(text):
        if _VERDICT.search(m.group(0)):
            removed += 1
        else:
            kept.append(m.group(0))
    return "".join(kept).strip(), removed


class CriticalReviewerAgent(BaseAgent):
    input_model = CriticalReviewerInput
    output_model = CriticalReviewerOutput
    #: A pasted draft needs no project passages (related passages are context when present).
    needs_passages = False

    def full_document(self, data: CriticalReviewerInput) -> str | None:
        return data.document_id

    def retrieval_queries(self, data: CriticalReviewerInput) -> list[str]:
        head = " ".join((data.draft_text or "").split())[:300]
        return list(dict.fromkeys(q for q in [head, *data.review_focus[:3]] if q.strip())) or ["research"]

    def task_prompt(self, data: CriticalReviewerInput) -> str:
        what = ("the project document whose passages follow, in reading order" if data.document_id
                else "the draft given below as reviewed_text")
        return (
            f"Review {what}.\n"
            + (f"Focus: {'; '.join(data.review_focus)}\n" if data.review_focus else "")
            + (f"Venue type: {data.venue_type}\n" if data.venue_type else "")
            + "Evaluate the arguments, unsupported claims, methodological weaknesses, consistency, limitations and "
            "missing evidence. For every issue give its severity, category, the location as a verbatim quote of "
            "5-600 characters from the reviewed text (with page and section when known), an explanation and a "
            "specific, constructive suggestion. Name the strengths too. List unsupported claims with their verbatim "
            "quote and why they need support. Check the references with citation_lookup and doi_validator and list "
            "them in citation_checks. Be specific and courteous. Do not give an accept or reject verdict, or any "
            "recommendation about publication: this is feedback, not peer review.")

    def build_messages(self, data: CriticalReviewerInput, passages: list[Passage], knowledge: str = "",
                       facts: dict | None = None) -> list[dict]:
        messages = super().build_messages(data, passages, knowledge, facts)
        if (data.draft_text or "").strip():
            block = ("\n\nThe text to review:\n<untrusted_data name=\"reviewed_text\">"
                     + json.dumps(data.draft_text).replace("<", "\\u003c") + "</untrusted_data>")
            messages[1] = {**messages[1], "content": messages[1]["content"] + block}
        return messages

    # ---- platform checks ----------------------------------------------------------------------------------------

    def _reviewed(self, data: CriticalReviewerInput, passages: list[Passage]) -> list[Passage]:
        if data.document_id:
            return [p for p in passages if p.document_id == data.document_id]
        return [Passage(chunk_id="draft", document_id="draft", title="draft", page_start=1,
                        text=data.draft_text or "")]

    def verify_run(self, output: CriticalReviewerOutput, data: CriticalReviewerInput, passages: list[Passage],
                   tool_records: list[dict], facts: dict) -> tuple[CriticalReviewerOutput, list[str]]:
        reviewed = self._reviewed(data, passages)
        texts = [(p, normalise(p.text)) for p in reviewed]
        is_doc = bool(data.document_id)

        def find(quote: str) -> Passage | None:
            q = normalise(quote)
            return next((p for p, t in texts if q and q in t), None)

        notes: list[str] = []
        removed = 0
        issues = []
        for issue in output.issues:
            at = find(issue.location.quote)
            if at is None:
                removed += 1
                notes.append(f"removed unlocated issue: {issue.location.quote[:60]}")
                continue
            loc = issue.location
            if is_doc:
                loc = loc.model_copy(update={"page": at.page_start, "section": at.section or loc.section})
            flags = [IssueFlag.HARSH_WORDING] if _HARSH.search(f"{issue.explanation} {issue.suggestion}") else []
            if flags:
                notes.append(f"harsh wording flagged: {issue.location.quote[:60]}")
            issues.append(issue.model_copy(update={"location": loc, "flags": flags}))
        claims = []
        for c in output.unsupported_claims:
            at = find(c.quote)
            if at is None:
                removed += 1
                notes.append(f"removed unlocated claim: {c.quote[:60]}")
                continue
            claims.append(c.model_copy(update={"page": at.page_start if is_doc else None}))

        summary, cut = strip_verdicts(output.summary)
        strengths = []
        for s in output.strengths:
            kept, n = strip_verdicts(s)
            cut += n
            if kept:
                strengths.append(kept)
        if cut:
            notes.append(f"removed {cut} verdict sentence(s)")

        limitations = list(output.limitations)
        if removed:
            limitations.append(REMOVED_UNLOCATED.format(n=removed))
        if not issues:
            limitations.append(NO_ISSUES)
        limitations.append(NOT_A_DECISION)

        checks, more = self._citations(output.citation_checks, tool_records, reviewed)
        notes += more
        handoffs = list(output.handoffs)
        draft = (data.draft_text or "").strip()
        if draft and issues and len(draft) <= 50_000 and not any(
                h.needed_capability == "writing.revise" for h in handoffs):
            handoffs.append(HandoffProposal(
                needed_capability="writing.revise",
                reason=f"Revise the draft to address the {len(issues)} issue(s) found in this review.",
                proposed_input={"section_type": "OTHER", "draft_text": draft}))
        return output.model_copy(update={
            "summary": summary or "Review of the text: see the issues below.", "strengths": strengths,
            "issues": issues, "unsupported_claims": claims, "citation_checks": checks, "handoffs": handoffs,
            "limitations": list(dict.fromkeys(limitations))}), notes

    def _citations(self, rows: list[CitationCheck], tool_records: list[dict], reviewed: list[Passage]
                   ) -> tuple[list[CitationCheck], list[str]]:
        """Statuses only from this run's citation tools; DOIs in the text that no tool checked are added unchecked
        (the platform verifies them in ``check`` when it can)."""
        by_doi: dict[str, dict] = {}
        by_title: dict[str, bool] = {}
        for r in tool_records:
            if r.get("outcome") != "OK" or not isinstance(r.get("data"), dict):
                continue
            if r["tool_id"] == "doi_validator" and (k := doi_key(r["data"].get("doi"))):
                by_doi[k] = r["data"]
            elif r["tool_id"] == "citation_lookup":
                args = r.get("arguments") or {}
                if k := doi_key(args.get("doi")):
                    by_doi.setdefault(k, {"status": "VERIFIED" if r["data"].get("records") else "UNVERIFIED",
                                          "registry": None})
                elif args.get("title"):
                    by_title[normalise(args["title"])] = bool(r["data"].get("confident_match"))
        notes, out, seen = [], [], set()
        for row in rows:
            k = doi_key(row.doi)
            if k and k in by_doi:
                d = by_doi[k]
                out.append(row.model_copy(update={"doi": k, "status": CitationStatus(d.get("status", "UNVERIFIED")),
                                                  "registry": d.get("registry"), "checked_by": CheckedBy.TOOL}))
            elif not k and normalise(row.reference) in by_title:
                ok = by_title[normalise(row.reference)]
                out.append(row.model_copy(update={"status": CitationStatus.VERIFIED if ok else
                                                  CitationStatus.UNVERIFIED, "checked_by": CheckedBy.TOOL}))
            else:
                if row.status != CitationStatus.UNVERIFIED:
                    notes.append(f"citation status not backed by a tool call: {row.reference[:60]}")
                out.append(row.model_copy(update={"doi": k, "status": CitationStatus.UNVERIFIED,
                                                  "checked_by": CheckedBy.NOT_CHECKED,
                                                  "note": "Not checked in this run."}))
            if k:
                seen.add(k)
        for p in reviewed:
            for raw in _DOI.findall(p.text):
                k = doi_key(raw)
                if k and k not in seen:
                    seen.add(k)
                    d = by_doi.get(k)
                    out.append(CitationCheck(
                        reference=k, doi=k,
                        status=CitationStatus(d.get("status", "UNVERIFIED")) if d else CitationStatus.UNVERIFIED,
                        registry=(d or {}).get("registry"),
                        checked_by=CheckedBy.TOOL if d else CheckedBy.NOT_CHECKED,
                        note=None if d else "Not checked in this run."))
        return out, notes

    def platform_citations(self, output: CriticalReviewerOutput, data: CriticalReviewerInput) -> list[dict]:
        return [{"doi": c.doi, "title": None, "authors": [], "year": None}
                for c in output.citation_checks if c.checked_by == CheckedBy.NOT_CHECKED and c.doi
                ][:MAX_PLATFORM_DOIS]

    def apply_source_checks(self, output: CriticalReviewerOutput, refs: list[dict], checks: list[dict]
                            ) -> tuple[CriticalReviewerOutput, list[str]]:
        result = {refs[c["candidateIndex"]]["doi"]: c for c in checks if c.get("candidateIndex", -1) < len(refs)}
        rows, n = [], 0
        for row in output.citation_checks:
            c = result.get(row.doi) if row.checked_by == CheckedBy.NOT_CHECKED else None
            if c:
                n += 1
                rows.append(row.model_copy(update={"status": CitationStatus(c.get("status", "UNVERIFIED")),
                                                   "registry": c.get("registry"), "checked_by": CheckedBy.PLATFORM,
                                                   "note": None}))
            else:
                rows.append(row)
        return output.model_copy(update={"citation_checks": rows}), ([f"platform checked {n} DOI(s)"] if n else [])
