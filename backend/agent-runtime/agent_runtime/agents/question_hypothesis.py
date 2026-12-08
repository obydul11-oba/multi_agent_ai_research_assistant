"""Research Question and Hypothesis Agent (blueprint Ch.12.6).

Governing rule: every hypothesis is stored with finding_type HYPOTHESIS and is never auto-upgraded to SUPPORTED.

What the platform enforces, whatever the model writes:

- every hypothesis becomes one claim ``Hypothesis: <statement>`` of type HYPOTHESIS, without evidence, so it is a
  reviewable finding that no evidence check can promote (the checks downgrade only, Ch.24.2); a model claim that
  restates a hypothesis is folded into it, whatever type the model gave it;
- the main failure modes (untestable or compound hypotheses, hidden assumptions; Ch.12.6) are flagged per hypothesis
  by fixed rules (``flags``), never silently fixed: the person decides;
- ``refines_draft`` is true only when the person gave a draft question;
- the project's approved findings (notably approved gaps) are used as context; their absence is stated.
"""
from enum import StrEnum

from pydantic import Field

from agent_runtime.agents.base import BaseAgent, locate, normalise
from agent_runtime.schemas.common import AgentOutput, Claim, FindingType, Passage, Strict


class ResearchConstraints(Strict):
    time: str | None = Field(default=None, max_length=1000)
    data: str | None = Field(default=None, max_length=1000)
    resources: str | None = Field(default=None, max_length=1000)


class QuestionHypothesisInput(Strict):
    topic: str = Field(min_length=3, max_length=2000)
    draft_question: str | None = Field(default=None, max_length=2000)
    constraints: ResearchConstraints = Field(default_factory=ResearchConstraints)


class ResearchQuestion(Strict):
    question: str = Field(min_length=10)
    clarity_assessment: str
    scope_assessment: str
    refines_draft: bool = False


class Direction(StrEnum):
    POSITIVE = "POSITIVE"
    NEGATIVE = "NEGATIVE"
    DIFFERENCE = "DIFFERENCE"
    NON_DIRECTIONAL = "NON_DIRECTIONAL"


class HypothesisFlag(StrEnum):
    """Set by the platform's rules, never by the model (Ch.12.6 main failure modes)."""
    COMPOUND = "COMPOUND"                          # more than one outcome, or two predictions joined in one statement
    NULL_NOT_DISTINCT = "NULL_NOT_DISTINCT"        # the null form repeats the hypothesis or is empty in substance
    FALSIFICATION_VAGUE = "FALSIFICATION_VAGUE"    # no concrete observation that would refute it
    VARIABLE_OVERLAP = "VARIABLE_OVERLAP"          # a variable is both independent and dependent


class Hypothesis(Strict):
    statement: str = Field(min_length=10)
    independent_variables: list[str] = Field(min_length=1)
    dependent_variables: list[str] = Field(min_length=1)
    control_variables: list[str] = Field(default_factory=list)
    direction: Direction
    null_hypothesis: str
    falsification_test: str
    flags: list[HypothesisFlag] = Field(default_factory=list)


class QuestionHypothesisOutput(AgentOutput):
    questions: list[ResearchQuestion] = Field(min_length=1)
    objectives: list[str]
    hypotheses: list[Hypothesis]
    assumptions: list[str] = Field(default_factory=list)


HYPOTHESIS_PREFIX = "Hypothesis: "
NO_FINDINGS = "No approved findings were available; questions were formulated from the topic and documents alone."
FLAG_NOTE = {
    HypothesisFlag.COMPOUND: "may be compound: consider splitting it into one prediction per outcome",
    HypothesisFlag.NULL_NOT_DISTINCT: "its null form does not state a distinct no-effect outcome",
    HypothesisFlag.FALSIFICATION_VAGUE: "its falsification test names no concrete observation or threshold",
    HypothesisFlag.VARIABLE_OVERLAP: "a variable is listed as both independent and dependent",
}

#: Words a usable falsification test tends to contain: something observed, measured or compared.
_CONCRETE = ("measur", "observ", "compar", "differ", "significan", "threshold", "%", "percent", "rate", "score",
             "accuracy", "level", "no change", "no difference", "fail", "lower", "higher", "greater", "less")
_JOINERS = (" and also ", " and will ", " and it ", "; ", " as well as ")


def flags_for(h: Hypothesis) -> list[HypothesisFlag]:
    flags: list[HypothesisFlag] = []
    statement = f" {normalise(h.statement)} "
    if len(h.dependent_variables) > 1 or any(j in statement for j in _JOINERS):
        flags.append(HypothesisFlag.COMPOUND)
    null = normalise(h.null_hypothesis)
    if len(null) < 10 or null == normalise(h.statement):
        flags.append(HypothesisFlag.NULL_NOT_DISTINCT)
    test = normalise(h.falsification_test)
    if len(test) < 20 or not any(w in test for w in _CONCRETE):
        flags.append(HypothesisFlag.FALSIFICATION_VAGUE)
    if {normalise(v) for v in h.independent_variables} & {normalise(v) for v in h.dependent_variables}:
        flags.append(HypothesisFlag.VARIABLE_OVERLAP)
    return flags


def _restates(text: str, hypotheses: list[str]) -> bool:
    """Same statement, or one contains the other (both long enough to mean something)."""
    return any(text == h or (len(text) >= 20 and len(h) >= 20 and (text in h or h in text)) for h in hypotheses)


def hypothesis_claim(h: Hypothesis) -> Claim:
    return Claim(statement=f"{HYPOTHESIS_PREFIX}{h.statement}", finding_type=FindingType.HYPOTHESIS, evidence=[])


class QuestionHypothesisAgent(BaseAgent):
    input_model = QuestionHypothesisInput
    output_model = QuestionHypothesisOutput
    #: Works from the topic: a project without documents is not an error.
    needs_passages = False

    def retrieval_queries(self, data: QuestionHypothesisInput) -> list[str]:
        base = data.draft_question or data.topic
        return list(dict.fromkeys([data.topic, base, f"{data.topic} limitations future work",
                                   f"{data.topic} variables measured outcomes"]))

    def adjust_context(self, context: dict | None, data: QuestionHypothesisInput) -> tuple[dict | None, list[str]]:
        return context, [] if (context or {}).get("findings") else [NO_FINDINGS]

    def task_prompt(self, data: QuestionHypothesisInput) -> str:
        c = data.constraints
        limits = [f"{k}: {v}" for k, v in (("time", c.time), ("data", c.data), ("resources", c.resources)) if v]
        return (
            f"Topic: {data.topic}\n"
            + (f"Draft question: {data.draft_question}\n" if data.draft_question else "No draft question was given.\n")
            + (f"Constraints: {'; '.join(limits)}\n" if limits else "")
            + "Formulate one to three research questions, each with an assessment of its clarity and scope (set"
            " refines_draft when it improves the draft), the objectives, and testable hypotheses. For each"
            " hypothesis give one prediction only, its independent, dependent and control variables, the expected"
            " direction, the null form, and a concrete observation that would falsify it. List hidden assumptions."
            " Start from approved research gaps in the project knowledge when there are any. Background facts taken"
            " from the passages may be SUPPORTED claims with verbatim quotes; never present a hypothesis as a claim:"
            " the platform records each hypothesis as a HYPOTHESIS. Leave flags empty: the platform sets them."
            " If a methodology should be designed next, propose a handoff to methodology.design with the research"
            " question.")

    def verify(self, output: QuestionHypothesisOutput, passages: list[Passage]
               ) -> tuple[QuestionHypothesisOutput, list[str]]:
        hypotheses, limitations = [], list(output.limitations)
        for n, h in enumerate(output.hypotheses, start=1):
            flags = flags_for(h)
            hypotheses.append(h.model_copy(update={"flags": flags}))
            if flags:
                limitations.append(f"Hypothesis {n} " + "; ".join(FLAG_NOTE[f] for f in flags) + ".")
        # A model claim that restates a hypothesis is replaced by the platform's HYPOTHESIS claim.
        restated = [normalise(h.statement) for h in hypotheses]
        own, notes = [], []
        for claim in output.claims:
            if _restates(normalise(claim.statement.removeprefix(HYPOTHESIS_PREFIX)), restated):
                if claim.finding_type != FindingType.HYPOTHESIS:
                    notes.append(f"hypothesis claimed as {claim.finding_type.value}, kept as HYPOTHESIS: "
                                 f"{claim.statement[:60]}")
                continue
            own.append(claim)
        kept, located = locate(own, {p.chunk_id: p for p in passages})
        notes += located
        out = output.model_copy(update={"claims": kept + [hypothesis_claim(h) for h in hypotheses],
                                        "hypotheses": hypotheses, "limitations": limitations})
        return out, notes

    def verify_tools(self, output: QuestionHypothesisOutput, tool_records: list[dict], data: QuestionHypothesisInput
                     ) -> tuple[QuestionHypothesisOutput, list[str]]:
        """A question can refine a draft only when the person gave one (the input is known here, not in verify)."""
        if data.draft_question or not any(q.refines_draft for q in output.questions):
            return output, []
        questions = [q.model_copy(update={"refines_draft": False}) for q in output.questions]
        return output.model_copy(update={"questions": questions}), ["refines_draft cleared: no draft was given"]

    def after_check(self, output: QuestionHypothesisOutput, data: QuestionHypothesisInput
                    ) -> tuple[QuestionHypothesisOutput, list[str]]:
        """Whatever the checks did, a hypothesis claim stays a HYPOTHESIS (Ch.12.6 governing rule)."""
        claims, notes = [], []
        for claim in output.claims:
            if claim.statement.startswith(HYPOTHESIS_PREFIX) and claim.finding_type != FindingType.HYPOTHESIS:
                notes.append(f"kept as HYPOTHESIS: {claim.statement[:60]}")
                claim = claim.model_copy(update={"finding_type": FindingType.HYPOTHESIS})
            claims.append(claim)
        return output.model_copy(update={"claims": claims}), notes
