"""Research Gap Analysis Agent (blueprint Ch.12.5, Ch.12.12, Ch.23.6).

Governing rule: a gap is EVIDENCE_BACKED only if at least one located quote shows a stated limitation or two sources
show an inconsistency; otherwise SPECULATIVE. Coverage wording is always bounded ("not found among the N sources
examined"). Keys are snake_case like every agent payload (Ch.20.1), unlike the camelCase illustration in Ch.12.12.

What the platform enforces, whatever the model writes:

- retrieval looks for limitation, future-work, discussion and inconsistency passages (Ch.23.6);
- approved findings are used only when asked, and their absence is stated (Workflow D);
- external search tools are offered only when ``run_external_search`` is set;
- the label follows the rule above, from located quotes only;
- ``sources_examined`` counts the distinct documents the run saw, and the coverage sentence is written by the
  platform; the model's own coverage text is kept only when it makes no absolute claim;
- after the run, each gap is searched for counter-evidence (engine ``check`` node): a contradicting passage is added
  to ``counter_evidence`` and makes the gap SPECULATIVE;
- every gap also becomes a claim (EVIDENCE_BACKED as INTERPRETATION with its quotes, SPECULATIVE as HYPOTHESIS), so
  gaps are reviewable findings like any other.
"""
import re
from enum import StrEnum

from pydantic import Field

from agent_runtime.agents.base import BaseAgent, locate, normalise
from agent_runtime.schemas.common import AgentOutput, Claim, EvidenceRef, FindingType, Passage, RetrievalRequest, \
    Strict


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


#: Tools that reach outside the project; offered only when the user asks for an external search.
EXTERNAL_TOOLS = ("academic_search", "citation_lookup")
#: Passages judged per gap when searching for counter-evidence.
COUNTER_PASSAGES = 3
GAP_CLAIM_PREFIX = "Research gap: "
NO_FINDINGS = "No approved findings were available; gaps were identified from the documents alone."
FINDINGS_OFF = "Approved findings were not used, as requested."

#: Wording that claims more than the run can know (Ch.12.5: never say that nobody has studied something).
_ABSOLUTE = re.compile(
    r"\b(no(body| one)|never( been)?|not (yet )?(been )?(studied|explored|investigated|examined|addressed) (at all|"
    r"anywhere|by anyone)|no (prior|previous|existing) (work|research|study|studies)|first to|has not been studied|"
    r"have not been studied|completely (unexplored|ignored)|entirely (unexplored|ignored))\b", re.I)


def absolute(text: str) -> bool:
    return bool(_ABSOLUTE.search(text))


def coverage_sentence(n: int, external: bool) -> str:
    noun = "source" if n == 1 else "sources"
    return (f"Not found among the {n} {noun} examined. "
            + ("An external scholarly search was also run." if external else "No external search was run."))


class ResearchGapAgent(BaseAgent):
    input_model = ResearchGapInput
    output_model = ResearchGapOutput

    # ---- context ------------------------------------------------------------------------------------------------

    def retrieval_queries(self, data: ResearchGapInput) -> list[str]:
        q = data.focus_question
        return [q, f"{q} limitations", f"{q} future work", f"{q} discussion", f"{q} inconsistent results"]

    def retrieval_plan(self, data: ResearchGapInput) -> list[RetrievalRequest]:
        """One fused search (Ch.23.6): the question plus limitation, future-work, discussion and inconsistency."""
        return [RetrievalRequest(queries=self.retrieval_queries(data), document_ids=data.document_ids, limit=30)]

    def adjust_context(self, context: dict | None, data: ResearchGapInput) -> tuple[dict | None, list[str]]:
        ctx = dict(context or {})
        if not data.use_approved_findings:
            return {**ctx, "findings": []}, [FINDINGS_OFF]
        if not ctx.get("findings"):
            return context, [NO_FINDINGS]
        return context, []

    def tool_limits(self, data: ResearchGapInput) -> dict[str, int]:
        if data.run_external_search:
            return dict(self.config.tools)
        return {t: n for t, n in self.config.tools.items() if t not in EXTERNAL_TOOLS}

    def task_prompt(self, data: ResearchGapInput) -> str:
        return (
            f"Focus question: {data.focus_question}\n"
            "Identify research gaps for this question from the passages below and the approved findings, if any."
            " For each gap give its type, a description, and the verbatim quotes (with chunk_id) that show a stated"
            " limitation, missing evaluation or an inconsistency between sources. Label a gap EVIDENCE_BACKED only"
            " when such a quote exists (for an INCONSISTENCY, quotes from two different documents); otherwise label"
            " it SPECULATIVE. Report any passage that suggests the gap is already addressed as counter_evidence."
            " Never write that nobody has studied something: the platform writes the coverage sentence."
            + (" You may use academic_search to look beyond the project." if data.run_external_search
               else " Do not search outside the project.")
            + " If another agent should follow up, propose a handoff by capability (for example paper.search),"
              " with identifiers and task text only.")

    # ---- deterministic checks -----------------------------------------------------------------------------------

    def verify(self, output: ResearchGapOutput, passages: list[Passage]) -> tuple[ResearchGapOutput, list[str]]:
        by_id = {p.chunk_id: p for p in passages}
        claims, notes = locate(output.claims, by_id)
        gaps = []
        for gap in output.gaps:
            supporting = _located(gap.supporting, by_id)
            counter = _located(gap.counter_evidence, by_id)
            if len(supporting) != len(gap.supporting) or len(counter) != len(gap.counter_evidence):
                notes.append(f"removed unlocatable gap evidence: {gap.title[:60]}")
            update: dict = {"supporting": supporting, "counter_evidence": counter}
            if gap.label == GapLabel.EVIDENCE_BACKED and not backed(gap.gap_type, supporting, by_id):
                update["label"] = GapLabel.SPECULATIVE
                notes.append(f"EVIDENCE_BACKED -> SPECULATIVE (no located quote shows it): {gap.title[:60]}")
            gaps.append(gap.model_copy(update=update))
        examined = len({p.document_id for p in passages})
        return output.model_copy(update={"claims": claims, "gaps": gaps, "sources_examined": examined}), notes

    def verify_tools(self, output: ResearchGapOutput, tool_records: list[dict], data: ResearchGapInput
                     ) -> tuple[ResearchGapOutput, list[str]]:
        external = any(r.get("tool_id") == "academic_search" and r.get("outcome") == "OK" for r in tool_records)
        notes: list[str] = []
        gaps = []
        for gap in output.gaps:
            coverage = coverage_sentence(output.sources_examined, external)
            own = gap.coverage.strip()
            if own and absolute(own):
                notes.append(f"replaced absolute coverage wording: {gap.title[:60]}")
            elif own and "not found" not in own.casefold() and normalise(own) not in normalise(coverage):
                # The model's own count could disagree with the platform's: only extra remarks are kept.
                coverage = f"{coverage} {own}"
            gaps.append(gap.model_copy(update={"coverage": coverage}))
        out = output.model_copy(update={"gaps": gaps, "external_search_run": external})
        return out.model_copy(update={"claims": out.claims + [gap_claim(g) for g in gaps]}), notes

    # ---- counter-evidence (engine check node) -------------------------------------------------------------------

    def counter_searches(self, output: ResearchGapOutput, data: ResearchGapInput
                         ) -> list[tuple[int, RetrievalRequest, str]]:
        """One search per gap for passages that would show it is already addressed (Ch.23.6)."""
        out = []
        for i, gap in enumerate(output.gaps):
            queries = list(dict.fromkeys([gap.title, f"{gap.title} evaluated", gap.description[:300]]))
            out.append((i, RetrievalRequest(queries=queries, document_ids=data.document_ids,
                                            limit=COUNTER_PASSAGES + len(gap.supporting) + 2),
                        f"{gap.title}. {gap.description}"))
        return out

    def counter_exclude(self, output: ResearchGapOutput, index: int) -> set[str]:
        gap = output.gaps[index]
        return {e.chunk_id for e in gap.supporting} | {e.chunk_id for e in gap.counter_evidence}

    def apply_counter(self, output: ResearchGapOutput, found: dict[int, list[tuple[Passage, str]]]
                      ) -> tuple[ResearchGapOutput, list[str]]:
        """A passage the judge finds CONTRADICTS the gap is counter-evidence, and the gap becomes SPECULATIVE."""
        notes: list[str] = []
        gaps = list(output.gaps)
        for i, judged in found.items():
            gap = gaps[i]
            added = [EvidenceRef(chunk_id=p.chunk_id, quote=_quote(p.text)) for p, verdict in judged
                     if verdict == "CONTRADICTS" and _quote(p.text)]
            if not added:
                continue
            update: dict = {"counter_evidence": gap.counter_evidence + added}
            if gap.label == GapLabel.EVIDENCE_BACKED:
                update["label"] = GapLabel.SPECULATIVE
            notes.append(f"counter-evidence found ({len(added)}): {gap.title[:60]}")
            gaps[i] = gap.model_copy(update=update)
        return output.model_copy(update={"gaps": gaps}), notes

    def after_check(self, output: ResearchGapOutput, data: ResearchGapInput) -> tuple[ResearchGapOutput, list[str]]:
        """Keeps each gap and its claim in step: a contradicted claim makes its gap SPECULATIVE, and a SPECULATIVE
        gap's claim is a HYPOTHESIS."""
        claims, gaps, notes = list(output.claims), list(output.gaps), []
        offset = len(claims) - len(gaps)
        for i, gap in enumerate(gaps):
            j = offset + i
            if j < 0 or not claims[j].statement.startswith(GAP_CLAIM_PREFIX):
                continue
            claim = claims[j]
            if claim.finding_type == FindingType.UNVERIFIED and gap.label == GapLabel.EVIDENCE_BACKED:
                gaps[i] = gap.model_copy(update={"label": GapLabel.SPECULATIVE})
                notes.append(f"EVIDENCE_BACKED -> SPECULATIVE (its evidence does not hold): {gap.title[:60]}")
            elif gaps[i].label == GapLabel.SPECULATIVE and claim.finding_type == FindingType.INTERPRETATION:
                claims[j] = claim.model_copy(update={"finding_type": FindingType.HYPOTHESIS})
        return output.model_copy(update={"claims": claims, "gaps": gaps}), notes


def backed(gap_type: GapType, supporting: list[EvidenceRef], by_id: dict[str, Passage]) -> bool:
    """Ch.12.5: one located quote showing a limitation; for an inconsistency, quotes from two documents."""
    if gap_type == GapType.INCONSISTENCY:
        return len({by_id[e.chunk_id].document_id for e in supporting}) >= 2
    return bool(supporting)


def gap_claim(gap: Gap) -> Claim:
    backed_ = gap.label == GapLabel.EVIDENCE_BACKED
    return Claim(statement=f"{GAP_CLAIM_PREFIX}{gap.title}. {gap.description}",
                 finding_type=FindingType.INTERPRETATION if backed_ else FindingType.HYPOTHESIS,
                 evidence=list(gap.supporting) if backed_ else [])


def _located(refs: list[EvidenceRef], by_id: dict[str, Passage]) -> list[EvidenceRef]:
    return [e for e in refs if e.chunk_id in by_id and normalise(e.quote) in normalise(by_id[e.chunk_id].text)]


def _quote(text: str) -> str | None:
    clean = " ".join(text.split())
    if len(clean) < 20:
        return None
    return clean if len(clean) <= 600 else clean[:600].rsplit(" ", 1)[0]
