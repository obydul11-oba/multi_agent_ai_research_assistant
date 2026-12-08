"""Research Methodology Agent (blueprint Ch.12.7).

Governing rule: always presents at least one alternative with trade-offs and flags where ethics approval is likely.

What the platform enforces, whatever the model writes:

- the output schema requires at least one alternative, with trade-offs, that is not the recommended design again
  (a schema error, so the model gets one repair, Ch.11.5);
- ethics: when the question, constraints, ethical considerations or the proposed procedure involve people, personal
  or health data, animals or other sensitive settings (fixed term list), ``ethics_review_likely`` is set and a note
  names what triggered it; the model can add notes but cannot clear the flag. The notes are not legal or ethics
  advice: the institution's review board decides;
- a design without validity threats is stated as a limitation (Ch.12.7 failure mode "generic advice").
"""
import re
from enum import StrEnum

from pydantic import Field, model_validator

from agent_runtime.agents.base import BaseAgent, normalise
from agent_runtime.schemas.common import AgentOutput, Strict


class MethodologyInput(Strict):
    research_question: str = Field(min_length=10, max_length=4000)
    discipline: str = Field(min_length=2, max_length=200)
    constraints: list[str] = Field(default_factory=list, max_length=20)
    ethical_considerations: str | None = Field(default=None, max_length=4000)


class Approach(StrEnum):
    QUALITATIVE = "QUALITATIVE"
    QUANTITATIVE = "QUANTITATIVE"
    MIXED = "MIXED"


class DesignOption(Strict):
    approach: Approach
    design: str = Field(min_length=5)
    rationale: str = Field(min_length=20)


class Alternative(Strict):
    approach: Approach
    design: str = Field(min_length=5)
    trade_offs: str = Field(min_length=20)


class ValidityThreat(Strict):
    threat: str
    mitigation: str


class MethodologyOutput(AgentOutput):
    recommended_design: DesignOption
    alternatives: list[Alternative] = Field(min_length=1)
    framework: str
    procedure: list[str] = Field(min_length=1)
    evaluation_strategy: str
    validity_threats: list[ValidityThreat]
    ethics_review_likely: bool
    ethics_notes: list[str] = Field(default_factory=list)

    @model_validator(mode="after")
    def alternatives_differ(self) -> "MethodologyOutput":
        rec = (self.recommended_design.approach, normalise(self.recommended_design.design))
        if any((a.approach, normalise(a.design)) == rec for a in self.alternatives):
            raise ValueError("each alternative must be a different design from the recommended one")
        return self


ETHICS_DISCLAIMER = ("Ethics notes flag where approval is likely; they are not ethics or legal advice. Your "
                     "institution's review board decides.")
NO_THREATS = "No threats to validity were identified; treat the design as unreviewed."

#: Term -> what it means for ethics review. Matched as whole words (prefixes for plural and verb forms).
ETHICS_TERMS: dict[str, str] = {
    r"participant": "human participants",
    r"interview": "human participants (interviews)",
    r"survey|questionnaire": "human participants (surveys)",
    r"focus group": "human participants (focus groups)",
    r"patient|clinical|hospital": "patients or clinical settings",
    r"health record|medical record": "health records",
    r"personal data|personally identifiable|pii\b|gdpr": "personal data",
    r"child|minor\b|student": "children, minors or students",
    r"vulnerable": "vulnerable groups",
    r"consent": "informed consent",
    r"biometric|genetic|dna\b": "biometric or genetic data",
    r"animal|mice|\bmouse|\brats?\b": "animal subjects",
    r"farmer|worker|employee|household|communit": "people in the field (farmers, workers, households)",
    r"social media|user data|location data": "people's online or location data",
}
_ETHICS = [(re.compile(rf"\b(?:{p})", re.I), label) for p, label in ETHICS_TERMS.items()]


def ethics_triggers(*texts: str | None) -> list[str]:
    joined = " ".join(t for t in texts if t)
    return list(dict.fromkeys(label for rx, label in _ETHICS if rx.search(joined)))


class MethodologyAgent(BaseAgent):
    input_model = MethodologyInput
    output_model = MethodologyOutput
    #: Works from the question; documents and approved findings are context when present.
    needs_passages = False

    def retrieval_queries(self, data: MethodologyInput) -> list[str]:
        q = data.research_question
        return list(dict.fromkeys([q, f"{q} methods study design", f"{q} evaluation metrics",
                                   f"{data.discipline} research methods {q[:200]}"]))

    def task_prompt(self, data: MethodologyInput) -> str:
        return (
            f"Research question: {data.research_question}\n"
            f"Discipline: {data.discipline}\n"
            + (f"Constraints: {'; '.join(data.constraints)}\n" if data.constraints else "")
            + (f"Ethical considerations: {data.ethical_considerations}\n" if data.ethical_considerations else "")
            + "Recommend a qualitative, quantitative or mixed design for this question, with its rationale, and at"
            " least one different alternative with its trade-offs. Describe the framework, the procedure step by"
            " step, the evaluation strategy, and threats to validity with mitigations. Respect the constraints and"
            " say what is not feasible. Set ethics_review_likely and explain in ethics_notes where ethics approval is"
            " likely to be needed. Be specific to this question and discipline; generic advice is not useful."
            " Methods reported in the passages may be cited as SUPPORTED claims with verbatim quotes.")

    def verify_tools(self, output: MethodologyOutput, tool_records: list[dict], data: MethodologyInput
                     ) -> tuple[MethodologyOutput, list[str]]:
        """Ethics flag and the generic-advice check; needs the input, so it runs here rather than in verify."""
        notes: list[str] = []
        update: dict = {}
        triggers = ethics_triggers(data.research_question, " ".join(data.constraints), data.ethical_considerations,
                                   output.recommended_design.design, " ".join(output.procedure))
        ethics_notes = list(output.ethics_notes)
        if triggers:
            if not output.ethics_review_likely:
                notes.append(f"ethics_review_likely set by the platform ({', '.join(triggers)})")
            update["ethics_review_likely"] = True
            ethics_notes.append("Platform check: the study appears to involve " + ", ".join(triggers)
                                + "; ethics approval is likely to be needed.")
        if update.get("ethics_review_likely", output.ethics_review_likely):
            ethics_notes.append(ETHICS_DISCLAIMER)
        update["ethics_notes"] = list(dict.fromkeys(ethics_notes))
        if not output.validity_threats and NO_THREATS not in output.limitations:
            update["limitations"] = output.limitations + [NO_THREATS]
        return output.model_copy(update=update), notes
