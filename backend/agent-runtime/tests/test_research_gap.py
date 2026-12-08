"""Research Gap Agent (U14; blueprint Ch.12.5, Ch.23.6, Workflow D): retrieval for limitations, the evidence rule for
labels, bounded coverage, counter-evidence search, gaps as reviewable claims, and handoff proposals."""
import asyncio
import time

from langgraph.checkpoint.memory import InMemorySaver

from agent_runtime.agents.research_gap import (FINDINGS_OFF, GAP_CLAIM_PREFIX, NO_FINDINGS, Gap, GapLabel,
                                               GapType, ResearchGapAgent, ResearchGapInput, ResearchGapOutput,
                                               coverage_sentence)
from agent_runtime.catalog.manifests import load_manifests
from agent_runtime.knowledge.verification import EvidenceChecker
from agent_runtime.llm.fake import FakeLLMGateway
from agent_runtime.orchestrator.bootstrap import build_agent_registry
from agent_runtime.orchestrator.engine import ExecutionEngine
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.schemas.common import EvidenceRef, ExecutionSpec, Passage
from agent_runtime.tools.registry import ToolGateway, ToolRegistry

CONFIG = next(m.config for m in load_manifests() if m.config.id == "research-gap")
AGENT = ResearchGapAgent(CONFIG)
QUESTION = "Where is rice blast detection still weak?"


def run(c):
    return asyncio.run(c)


def passage(doc: str, n: int, text: str) -> Passage:
    return Passage(chunk_id=f"{doc}-c{n}", document_id=doc, title=f"Paper {doc}", page_start=3, text=text)


CORPUS = [
    passage("d1", 1, "A limitation of this study is that the detector was only tested on greenhouse images."),
    passage("d1", 2, "Accuracy reached 91 percent on the held-out greenhouse set."),
    passage("d2", 1, "Accuracy dropped to 70 percent when the detector was applied to field images."),
    passage("d3", 1, "Field trials already evaluated the detector across three regions with stable accuracy."),
]


class Core:
    """Answers the gap plan with the corpus and counter searches with the field-trial passage."""

    def __init__(self, findings=()):
        self.plans, self.stages, self.findings = [], [], list(findings)

    async def search_plan(self, spec, plan):
        self.plans.append(plan)
        if len(self.plans) == 1:
            return list(CORPUS[:3]), []
        return [CORPUS[0], CORPUS[3]], []

    async def search_knowledge(self, spec, queries):
        raise AssertionError("the gap agent searches through its plan")

    async def project_context(self, spec):
        return {"findings": self.findings}

    async def save_conversation_summary(self, spec, through_seq, summary):
        return True

    async def emit(self, spec, event_type, payload):
        self.stages.append(payload)

    async def cancel_requested(self, spec):
        return False


def spec(**input_) -> ExecutionSpec:
    return ExecutionSpec(execution_id="e1", attempt_no=1, project_id="p1", agent_id="research-gap",
                         agent_version="1.0.0", manifest_sha256=CONFIG.sha256(),
                         input={"focus_question": QUESTION, **input_}, granted_tools={},
                         token_budget=250_000, deadline_epoch_s=time.time() + 60)


def engine(core, checker=None):
    agents = AgentRegistry()
    agents.register(ResearchGapAgent, CONFIG)
    return ExecutionEngine(agents, ToolRegistry(), FakeLLMGateway(), core, InMemorySaver(), checker=checker)


def gap(title, label, gap_type=GapType.EVALUATION, supporting=(), coverage="Not found in the passages.") -> Gap:
    return Gap(title=title, gap_type=gap_type, label=label, description=f"{title} described.",
               supporting=list(supporting), counter_evidence=[], coverage=coverage, suggested_direction="Study it.")


def output(*gaps) -> ResearchGapOutput:
    return ResearchGapOutput(summary="s", claims=[], limitations=[], gaps=list(gaps), sources_examined=0)


# ---- context, retrieval and tools --------------------------------------------------------------------------------

def test_retrieval_looks_for_limitations_future_work_discussion_and_inconsistency():
    data = ResearchGapInput(focus_question=QUESTION, document_ids=["d1", "d2"])
    [req] = AGENT.retrieval_plan(data)
    assert req.queries == [QUESTION, f"{QUESTION} limitations", f"{QUESTION} future work",
                           f"{QUESTION} discussion", f"{QUESTION} inconsistent results"]
    assert req.document_ids == ["d1", "d2"] and req.chunk_types is None


def test_approved_findings_are_used_only_when_asked_and_their_absence_is_stated():
    ctx = {"findings": [{"statement": "x"}], "notes": []}
    off, why = AGENT.adjust_context(ctx, ResearchGapInput(focus_question=QUESTION, use_approved_findings=False))
    assert off["findings"] == [] and why == [FINDINGS_OFF] and ctx["findings"]          # caller's dict untouched
    same, why = AGENT.adjust_context(ctx, ResearchGapInput(focus_question=QUESTION))
    assert same is ctx and why == []
    _, why = AGENT.adjust_context({"findings": []}, ResearchGapInput(focus_question=QUESTION))
    assert why == [NO_FINDINGS]


def test_external_search_tools_are_offered_only_when_asked():
    s = spec()
    s = s.model_copy(update={"granted_tools": dict(CONFIG.tools)})
    closed = ToolGateway(ToolRegistry(), AGENT.tool_limits(ResearchGapInput(focus_question=QUESTION)), s, {},
                         lambda r: None)
    assert set(closed.allowed) == {"knowledge_search", "pdf_reader"}
    opened = AGENT.tool_limits(ResearchGapInput(focus_question=QUESTION, run_external_search=True))
    assert {"academic_search", "citation_lookup"} <= set(opened)


# ---- the evidence rule and coverage ------------------------------------------------------------------------------

def test_a_gap_is_evidence_backed_only_with_a_located_quote_or_two_sources_for_an_inconsistency():
    quote = EvidenceRef(chunk_id="d1-c1", quote="the detector was only tested on greenhouse images")
    made_up = EvidenceRef(chunk_id="d1-c1", quote="the detector was never tested in any condition")
    same_doc = [quote, EvidenceRef(chunk_id="d1-c2", quote="Accuracy reached 91 percent on the held-out")]
    two_docs = [quote, EvidenceRef(chunk_id="d2-c1", quote="Accuracy dropped to 70 percent when the detector")]
    out = output(gap("Greenhouse only", GapLabel.EVIDENCE_BACKED, supporting=[quote]),
                 gap("Invented", GapLabel.EVIDENCE_BACKED, supporting=[made_up]),
                 gap("One-sided", GapLabel.EVIDENCE_BACKED, GapType.INCONSISTENCY, same_doc),
                 gap("Field vs lab", GapLabel.EVIDENCE_BACKED, GapType.INCONSISTENCY, two_docs))
    checked, notes = AGENT.verify(out, CORPUS[:3])
    assert [g.label for g in checked.gaps] == [GapLabel.EVIDENCE_BACKED, GapLabel.SPECULATIVE,
                                               GapLabel.SPECULATIVE, GapLabel.EVIDENCE_BACKED]
    assert checked.gaps[1].supporting == []
    assert checked.sources_examined == 2
    assert any("unlocatable gap evidence: Invented" in n for n in notes)


def test_coverage_is_bounded_by_the_platform_and_gaps_become_claims():
    quote = EvidenceRef(chunk_id="d1-c1", quote="the detector was only tested on greenhouse images")
    out = output(gap("Greenhouse only", GapLabel.EVIDENCE_BACKED, supporting=[quote],
                     coverage="Nobody has ever studied this in the field."),
                 gap("Seasons", GapLabel.SPECULATIVE, coverage="Only one paper mentions seasons at all."))
    out = out.model_copy(update={"sources_examined": 4})
    checked, notes = AGENT.verify_tools(out, [], ResearchGapInput(focus_question=QUESTION))
    assert checked.gaps[0].coverage == "Not found among the 4 sources examined. No external search was run."
    assert checked.gaps[1].coverage.endswith("Only one paper mentions seasons at all.")
    assert any("absolute coverage" in n for n in notes) and checked.external_search_run is False
    claims = checked.claims
    assert [c.finding_type for c in claims] == ["INTERPRETATION", "HYPOTHESIS"]
    assert claims[0].statement.startswith(GAP_CLAIM_PREFIX) and claims[0].evidence == [quote]
    assert claims[1].evidence == []

    searched = [{"tool_id": "academic_search", "outcome": "OK", "data": {}}]
    again, _ = AGENT.verify_tools(out, searched, ResearchGapInput(focus_question=QUESTION, run_external_search=True))
    assert again.external_search_run and "external scholarly search was also run" in again.gaps[0].coverage
    assert coverage_sentence(1, False).startswith("Not found among the 1 source examined.")


# ---- end to end on the fake provider -----------------------------------------------------------------------------

def test_fake_gap_run_labels_checks_counter_evidence_and_proposes_a_handoff():
    core = Core()
    out = run(engine(core, EvidenceChecker(FakeLLMGateway())).run(spec()))
    assert out["status"] == "COMPLETED"
    result = out["output"]
    backed, speculative = result["gaps"]
    assert backed["label"] == "EVIDENCE_BACKED" and backed["supporting"][0]["chunk_id"] == "d1-c1"
    assert speculative["label"] == "SPECULATIVE" and speculative["supporting"] == []
    assert result["sources_examined"] == 2 and result["external_search_run"] is False
    assert backed["coverage"].startswith("Not found among the 2 sources examined.")
    gap_claims = [c for c in result["claims"] if c["statement"].startswith(GAP_CLAIM_PREFIX)]
    assert [c["finding_type"] for c in gap_claims] == ["INTERPRETATION", "HYPOTHESIS"]
    assert NO_FINDINGS in result["limitations"]
    assert result["handoffs"][0]["needed_capability"] == "paper.search"
    assert result["handoffs"][0]["proposed_input"]["query"] == QUESTION
    # One retrieval plan, then one counter-evidence search per gap that excludes the gap's own quote.
    assert len(core.plans) == 3
    assert backed["counter_evidence"] == []                 # the fake judge never answers CONTRADICTS
    assert out["evidence_checks"]


class Contradicting(EvidenceChecker):
    """Judges the field-trial passage as contradicting any gap; everything else as not addressing it."""

    def __init__(self):
        super().__init__(FakeLLMGateway())
        self.counter_items = []

    async def judge(self, items, execution_id, attempt_no):
        if any("Field trials" in i["quote"] for i in items):
            self.counter_items = items
        return {(i["claim_index"], i["evidence_index"]):
                "CONTRADICTS" if "Field trials" in i["quote"] else "NOT_ADDRESSED" for i in items}


def test_a_contradicting_passage_becomes_counter_evidence_and_the_gap_speculative():
    checker = Contradicting()
    out = run(engine(Core(findings=[{"statement": "approved"}]), checker).run(spec()))
    backed, speculative = out["output"]["gaps"]
    assert backed["label"] == "SPECULATIVE"
    assert [e["chunk_id"] for e in backed["counter_evidence"]] == ["d3-c1"]
    assert [e["chunk_id"] for e in speculative["counter_evidence"]] == ["d3-c1"]
    # The gap's own supporting chunk is not judged as counter-evidence.
    assert not any(i["claim_index"] == 0 and i["quote"].startswith("A limitation") for i in checker.counter_items)
    gap_claims = [c for c in out["output"]["claims"] if c["statement"].startswith(GAP_CLAIM_PREFIX)]
    assert [c["finding_type"] for c in gap_claims] == ["HYPOTHESIS", "HYPOTHESIS"]
    assert any("counter-evidence found" in n for n in out["validation_notes"])
    assert NO_FINDINGS not in out["output"]["limitations"]


def test_without_a_checker_the_counter_search_is_skipped_with_a_note():
    core = Core()
    out = run(engine(core).run(spec(use_approved_findings=False)))
    assert len(core.plans) == 1
    assert any("counter-evidence search skipped" in n for n in out["validation_notes"])
    assert FINDINGS_OFF in out["output"]["limitations"]


def test_the_gap_agent_is_registered():
    assert build_agent_registry().resolve("research-gap", "1.0.0", CONFIG.sha256()).__class__ is ResearchGapAgent
