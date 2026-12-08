"""Fake-provider behaviour for the Question/Hypothesis and Methodology agents (U18), so ``LLM_PROVIDER=fake`` runs
them end to end.

Question/Hypothesis: one question built from the topic (refining the draft when there is one), two objectives, and two
hypotheses: a well-formed one, and a compound one (two outcomes) so the platform's flags show; one claim restates the
first hypothesis as SUPPORTED, which the platform folds into its HYPOTHESIS claim; one handoff to
``methodology.design`` carrying the question (the discipline is left for the person to fill in).

Methodology: a quantitative design with a mixed-methods alternative, procedure, evaluation and two validity threats;
``ethics_review_likely`` is false, so the platform's term check decides it.
"""
import re

from agent_runtime.llm.fake import ENRICHERS, FAKE_NOTICE

_FIELD = {name: re.compile(rf"^{label}: (.+)$", re.M) for name, label in
          [("topic", "Topic"), ("draft", "Draft question"), ("question", "Research question"),
           ("discipline", "Discipline")]}


def _field(messages: list[dict], name: str) -> str | None:
    for m in messages:
        if m.get("role") == "user" and isinstance(m.get("content"), str) and (f := _FIELD[name].search(m["content"])):
            return f.group(1).strip()
    return None


def questions(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    topic = _field(messages, "topic") or "the topic"
    draft = _field(messages, "draft")
    question = f"How accurately can {topic.rstrip('?.')} be achieved under field conditions?"
    first = (f"Detection accuracy for {topic.rstrip('?.')} is lower on field images than on greenhouse images.")
    out["questions"] = [{"question": question, "refines_draft": bool(draft),
                         "clarity_assessment": "Clear: names the outcome (accuracy) and the setting (field).",
                         "scope_assessment": "Narrow enough for one study; needs field images from one region."}]
    out["objectives"] = ["Measure detection accuracy on field images.",
                         "Compare it with accuracy on greenhouse images."]
    out["hypotheses"] = [
        {"statement": first, "independent_variables": ["image setting (field or greenhouse)"],
         "dependent_variables": ["detection accuracy"], "control_variables": ["rice variety", "camera"],
         "direction": "NEGATIVE",
         "null_hypothesis": "Detection accuracy does not differ between field and greenhouse images.",
         "falsification_test": "Refuted if field accuracy is not lower than greenhouse accuracy by more than 5 percent "
                               "on matched test sets.", "flags": []},
        {"statement": "Drone imaging improves detection accuracy and reduces scouting time.",
         "independent_variables": ["imaging method"], "dependent_variables": ["detection accuracy", "scouting time"],
         "control_variables": [], "direction": "POSITIVE",
         "null_hypothesis": "Drone imaging improves detection accuracy and reduces scouting time.",
         "falsification_test": "Try it.", "flags": []}]
    out["assumptions"] = ["Field images can be labelled as reliably as greenhouse images."]
    out["claims"] = [c for c in out.get("claims", []) if c["finding_type"] == "SUPPORTED"] + [
        {"statement": first, "finding_type": "SUPPORTED", "evidence": []}]
    out["summary"] = f"Fake research questions and hypotheses for: {topic}. {FAKE_NOTICE}"
    out["handoffs"] = [{"needed_capability": "methodology.design",
                        "reason": "A study design is needed to test the first hypothesis.",
                        "proposed_input": {"research_question": question}}]
    return out


def methodology(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    question = _field(messages, "question") or "the research question"
    out["recommended_design"] = {
        "approach": "QUANTITATIVE", "design": "Controlled comparison on matched field and greenhouse image sets",
        "rationale": f"The question ({question[:120]}) asks for a measured difference, which a controlled "
                     "comparison estimates directly."}
    out["alternatives"] = [{"approach": "MIXED", "design": "Field survey with expert interviews",
                            "trade_offs": "Explains why accuracy drops, but is slower and gives no single "
                                          "accuracy estimate."}]
    out["framework"] = "Diagnostic accuracy study (sensitivity, specificity, accuracy against expert labels)."
    out["procedure"] = ["Collect matched image sets from field plots and the greenhouse.",
                        "Have two experts label every image; resolve disagreements.",
                        "Run the detector on both sets and compute the metrics."]
    out["evaluation_strategy"] = "Compare accuracy with 95 percent confidence intervals; McNemar's test on pairs."
    out["validity_threats"] = [
        {"threat": "Label noise in field images", "mitigation": "Two expert labellers and agreement reported."},
        {"threat": "One region and season only", "mitigation": "State the limit; repeat in a second season."}]
    out["ethics_review_likely"] = False
    out["ethics_notes"] = []
    out["summary"] = f"Fake methodology for: {question[:160]}. {FAKE_NOTICE}"
    out["handoffs"] = []
    return out


ENRICHERS["QuestionHypothesisOutput"] = questions
ENRICHERS["MethodologyOutput"] = methodology
