"""Question/Hypothesis and Methodology agents (U18; blueprint Ch.12.6-12.7): hypotheses are always HYPOTHESIS claims
and flagged by fixed rules; methodology always has a different alternative and an ethics flag the model cannot
clear. Both run end to end on the fake provider through the real engine."""
import asyncio
import time

import pytest
from langgraph.checkpoint.memory import InMemorySaver
from pydantic import ValidationError

from agent_runtime.agents.methodology import (ETHICS_DISCLAIMER, NO_THREATS, MethodologyAgent, MethodologyInput,
                                              MethodologyOutput, ethics_triggers)
from agent_runtime.agents.question_hypothesis import (HYPOTHESIS_PREFIX, NO_FINDINGS, Hypothesis, HypothesisFlag,
                                                      QuestionHypothesisAgent, QuestionHypothesisInput,
                                                      QuestionHypothesisOutput, flags_for)
from agent_runtime.catalog.manifests import load_manifests
from agent_runtime.knowledge.verification import EvidenceChecker
from agent_runtime.llm.fake import FakeLLMGateway
from agent_runtime.orchestrator.bootstrap import build_agent_registry
from agent_runtime.orchestrator.engine import ExecutionEngine
from agent_runtime.schemas.common import Claim, EvidenceRef, ExecutionSpec, FindingType, Passage
from agent_runtime.tools.registry import ToolRegistry

CONFIGS = {m.config.id: m.config for m in load_manifests()}
QH = QuestionHypothesisAgent(CONFIGS["question-hypothesis"])
METHOD = MethodologyAgent(CONFIGS["methodology"])
PASSAGES = [Passage(chunk_id="d1-c1", document_id="d1", title="Paper d1", page_start=2,
                    text="A limitation of this study is that the detector was only tested on greenhouse images.")]


def hyp(statement="Field images give lower detection accuracy than greenhouse images.", **kw) -> Hypothesis:
    base = {"statement": statement, "independent_variables": ["image setting"],
            "dependent_variables": ["detection accuracy"], "direction": "NEGATIVE",
            "null_hypothesis": "Accuracy does not differ between settings.",
            "falsification_test": "Refuted if field accuracy is not lower by more than 5 percent on matched sets."}
    return Hypothesis(**{**base, **kw})


def qh_output(*hypotheses, claims=()) -> QuestionHypothesisOutput:
    return QuestionHypothesisOutput(
        summary="s", claims=list(claims), limitations=[], objectives=["o"], hypotheses=list(hypotheses),
        questions=[{"question": "How accurate is detection in the field?", "clarity_assessment": "c",
                    "scope_assessment": "s", "refines_draft": True}])


# ---- Question and Hypothesis ------------------------------------------------------------------------------------

def test_a_well_formed_hypothesis_has_no_flags():
    assert flags_for(hyp()) == []


@pytest.mark.parametrize("kw, flag", [
    ({"dependent_variables": ["accuracy", "scouting time"]}, HypothesisFlag.COMPOUND),
    ({"statement": "Drones raise accuracy; they also cut scouting time in half."}, HypothesisFlag.COMPOUND),
    ({"null_hypothesis": "Field images give lower detection accuracy than greenhouse images."},
     HypothesisFlag.NULL_NOT_DISTINCT),
    ({"falsification_test": "Try it and see."}, HypothesisFlag.FALSIFICATION_VAGUE),
    ({"independent_variables": ["Detection accuracy"]}, HypothesisFlag.VARIABLE_OVERLAP),
])
def test_the_failure_modes_are_flagged_by_fixed_rules(kw, flag):
    assert flag in flags_for(hyp(**kw))


def test_every_hypothesis_becomes_a_hypothesis_claim_and_restatements_are_folded_in():
    restated = Claim(statement="Field images give lower detection accuracy than greenhouse images.",
                     finding_type=FindingType.SUPPORTED,
                     evidence=[EvidenceRef(chunk_id="d1-c1", quote="the detector was only tested on greenhouse")])
    background = Claim(statement="One study tested only greenhouse images.", finding_type=FindingType.SUPPORTED,
                       evidence=[EvidenceRef(chunk_id="d1-c1", quote="the detector was only tested on greenhouse")])
    model_flags = hyp(statement="Drones raise accuracy and also cut time.", flags=[])
    out, notes = QH.verify(qh_output(hyp(), model_flags, claims=[restated, background]), PASSAGES)
    assert [c.finding_type for c in out.claims] == [FindingType.SUPPORTED, FindingType.HYPOTHESIS,
                                                     FindingType.HYPOTHESIS]
    assert out.claims[1].statement == HYPOTHESIS_PREFIX + hyp().statement and out.claims[1].evidence == []
    assert any("kept as HYPOTHESIS" in n for n in notes)
    assert out.hypotheses[1].flags == [HypothesisFlag.COMPOUND]
    assert any(lim.startswith("Hypothesis 2 may be compound") for lim in out.limitations)


def test_no_check_can_turn_a_hypothesis_claim_into_anything_else():
    out, _ = QH.verify(qh_output(hyp()), PASSAGES)
    tampered = out.model_copy(update={"claims": [c.model_copy(update={"finding_type": FindingType.SUPPORTED})
                                                 for c in out.claims]})
    fixed, notes = QH.after_check(tampered, QuestionHypothesisInput(topic="rice blast"))
    assert {c.finding_type for c in fixed.claims} == {FindingType.HYPOTHESIS} and notes


def test_a_question_refines_a_draft_only_when_one_was_given():
    out = qh_output(hyp())
    without, notes = QH.verify_tools(out, [], QuestionHypothesisInput(topic="rice blast"))
    assert without.questions[0].refines_draft is False and notes
    kept, _ = QH.verify_tools(out, [], QuestionHypothesisInput(topic="rice blast", draft_question="Does it work?"))
    assert kept.questions[0].refines_draft is True


def test_missing_approved_findings_are_stated():
    assert QH.adjust_context({"findings": []}, QuestionHypothesisInput(topic="rice"))[1] == [NO_FINDINGS]
    assert QH.adjust_context({"findings": [{"statement": "gap"}]}, QuestionHypothesisInput(topic="rice"))[1] == []


# ---- Methodology ------------------------------------------------------------------------------------------------

def m_output(**kw) -> dict:
    base = {"summary": "s", "claims": [], "limitations": [],
            "recommended_design": {"approach": "QUANTITATIVE", "design": "Controlled comparison",
                                   "rationale": "It measures the difference directly."},
            "alternatives": [{"approach": "MIXED", "design": "Survey with interviews",
                              "trade_offs": "Explains causes but is slower."}],
            "framework": "f", "procedure": ["collect", "label", "compare"], "evaluation_strategy": "e",
            "validity_threats": [{"threat": "t", "mitigation": "m"}], "ethics_review_likely": False}
    return {**base, **kw}


def test_an_alternative_is_required_and_must_differ_from_the_recommendation():
    with pytest.raises(ValidationError):
        MethodologyOutput.model_validate(m_output(alternatives=[]))
    with pytest.raises(ValidationError, match="different design"):
        MethodologyOutput.model_validate(m_output(alternatives=[
            {"approach": "QUANTITATIVE", "design": "controlled  comparison", "trade_offs": "None worth naming here."}]))
    with pytest.raises(ValidationError):
        MethodologyOutput.model_validate(m_output(alternatives=[
            {"approach": "MIXED", "design": "Survey", "trade_offs": "short"}]))


def test_ethics_terms_are_matched_as_words():
    assert ethics_triggers("Interviews with farmers and a survey of households") == [
        "human participants (interviews)", "human participants (surveys)",
        "people in the field (farmers, workers, households)"]
    assert ethics_triggers("Leaf images from a greenhouse") == []
    assert ethics_triggers("drone imagery of paddies") == []


def test_the_platform_sets_the_ethics_flag_and_the_model_cannot_clear_it():
    out = MethodologyOutput.model_validate(m_output())
    data = MethodologyInput(research_question="How do farmers decide when to spray against rice blast?",
                            discipline="agronomy", constraints=["one season"])
    checked, notes = METHOD.verify_tools(out, [], data)
    assert checked.ethics_review_likely is True and notes
    assert any("people in the field" in n for n in checked.ethics_notes) and ETHICS_DISCLAIMER in checked.ethics_notes
    plain = MethodologyInput(research_question="Does image resolution change detection accuracy?",
                             discipline="computer vision")
    unchanged, _ = METHOD.verify_tools(out, [], plain)
    assert unchanged.ethics_review_likely is False and unchanged.ethics_notes == []


def test_a_design_without_validity_threats_is_stated_as_a_limitation():
    out = MethodologyOutput.model_validate(m_output(validity_threats=[]))
    checked, _ = METHOD.verify_tools(out, [], MethodologyInput(research_question="Does resolution matter here?",
                                                               discipline="vision"))
    assert NO_THREATS in checked.limitations


# ---- end to end on the fake provider ----------------------------------------------------------------------------

class Core:
    def __init__(self, passages=(), findings=()):
        self.passages, self.findings, self.queries = list(passages), list(findings), []

    async def search_knowledge(self, spec, queries):
        self.queries.append(queries)
        return list(self.passages)

    async def search_plan(self, spec, plan):
        raise AssertionError("these agents search with their queries")

    async def project_context(self, spec):
        return {"findings": self.findings}

    async def save_conversation_summary(self, spec, through_seq, summary):
        return True

    async def emit(self, spec, event_type, payload):
        pass

    async def cancel_requested(self, spec):
        return False


def execute(agent_id: str, input_: dict, core: Core) -> dict:
    spec = ExecutionSpec(execution_id="e1", attempt_no=1, project_id="p1", agent_id=agent_id,
                         agent_version=CONFIGS[agent_id].version, manifest_sha256=CONFIGS[agent_id].sha256(),
                         input=input_, granted_tools={}, token_budget=250_000, deadline_epoch_s=time.time() + 60)
    engine = ExecutionEngine(build_agent_registry(), ToolRegistry(), FakeLLMGateway(), core, InMemorySaver(),
                             checker=EvidenceChecker(FakeLLMGateway()))
    return asyncio.run(engine.run(spec))


def test_fake_question_hypothesis_run_flags_the_compound_hypothesis_and_proposes_a_methodology():
    out = execute("question-hypothesis", {"topic": "rice blast detection"}, Core(PASSAGES))
    assert out["status"] == "COMPLETED"
    result = QuestionHypothesisOutput.model_validate(out["output"])
    assert result.questions[0].refines_draft is False
    good, compound = result.hypotheses
    assert good.flags == [] and HypothesisFlag.COMPOUND in compound.flags
    assert HypothesisFlag.NULL_NOT_DISTINCT in compound.flags and HypothesisFlag.FALSIFICATION_VAGUE in compound.flags
    hyps = [c for c in result.claims if c.statement.startswith(HYPOTHESIS_PREFIX)]
    assert len(hyps) == 2 and {c.finding_type for c in hyps} == {FindingType.HYPOTHESIS}
    assert not any(c.finding_type == FindingType.SUPPORTED and good.statement in c.statement for c in result.claims)
    assert NO_FINDINGS in result.limitations
    assert result.handoffs[0].needed_capability == "methodology.design"


def test_fake_question_hypothesis_runs_without_any_documents():
    out = execute("question-hypothesis", {"topic": "rice blast", "draft_question": "Does it work in fields?"}, Core())
    assert out["status"] == "COMPLETED"
    assert out["output"]["questions"][0]["refines_draft"] is True


def test_fake_methodology_run_has_a_different_alternative_and_the_platform_ethics_flag():
    out = execute("methodology", {"research_question": "How do farmers decide when to spray against rice blast?",
                                  "discipline": "agronomy"}, Core(PASSAGES))
    assert out["status"] == "COMPLETED"
    result = MethodologyOutput.model_validate(out["output"])
    assert result.alternatives[0].approach != result.recommended_design.approach
    assert result.ethics_review_likely is True and ETHICS_DISCLAIMER in result.ethics_notes
    plain = execute("methodology", {"research_question": "Does image resolution change detection accuracy?",
                                    "discipline": "computer vision"}, Core())
    assert plain["status"] == "COMPLETED" and plain["output"]["ethics_review_likely"] is False


# ---- rubric evaluation (Ch.12.6-12.7) ---------------------------------------------------------------------------

def test_rubric_scoring_reports_means_agreement_and_kappa():
    import json
    from agent_runtime.catalog.manifests import REPO_ROOT
    from agent_runtime.evals.rubric import score, weighted_kappa

    folder = REPO_ROOT / "evals" / "agents" / "question-hypothesis"
    rubric = json.loads((folder / "rubric.json").read_text())
    report = score(rubric, json.loads((folder / "ratings-sample.json").read_text()))
    assert report["items"] == 3 and report["raters"] == ["A", "B"]
    assert report["criteria"]["clarity"]["mean_by_rater"] == [3.67, 3.67]
    assert report["criteria"]["scope"]["within_one"] == 1.0
    assert weighted_kappa([1, 3, 5], [1, 3, 5], 1, 5) == 1.0
    assert weighted_kappa([3, 3], [3, 3], 1, 5) is None
    with pytest.raises(ValueError, match="whole number"):
        score(rubric, {"items": [{"id": "x", "raters": {"A": {"clarity": 6}, "B": {"clarity": 1}}}]})
    methodology_rubric = json.loads((REPO_ROOT / "evals" / "agents" / "methodology" / "rubric.json").read_text())
    assert set(methodology_rubric["criteria"]) == {"appropriateness", "threats_identified", "justification_quality"}
