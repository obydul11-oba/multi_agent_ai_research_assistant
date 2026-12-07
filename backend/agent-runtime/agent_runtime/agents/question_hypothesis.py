"""Research Question and Hypothesis Agent schemas (blueprint Ch.12.6).

Governing rule: every hypothesis is stored with finding_type HYPOTHESIS and is never auto-upgraded to SUPPORTED.
"""
from enum import StrEnum

from pydantic import Field

from agent_runtime.schemas.common import AgentOutput, Strict


class ResearchConstraints(Strict):
    time: str | None = Field(default=None, max_length=1000)
    data: str | None = Field(default=None, max_length=1000)
    resources: str | None = Field(default=None, max_length=1000)


class QuestionHypothesisInput(Strict):
    topic: str = Field(min_length=3, max_length=2000)
    draft_question: str | None = Field(default=None, max_length=2000)
    constraints: ResearchConstraints = Field(default_factory=ResearchConstraints)


class ResearchQuestion(Strict):
    question: str
    clarity_assessment: str
    scope_assessment: str
    refines_draft: bool = False


class Direction(StrEnum):
    POSITIVE = "POSITIVE"
    NEGATIVE = "NEGATIVE"
    DIFFERENCE = "DIFFERENCE"
    NON_DIRECTIONAL = "NON_DIRECTIONAL"


class Hypothesis(Strict):
    statement: str
    independent_variables: list[str] = Field(min_length=1)
    dependent_variables: list[str] = Field(min_length=1)
    control_variables: list[str] = Field(default_factory=list)
    direction: Direction
    null_hypothesis: str
    falsification_test: str


class QuestionHypothesisOutput(AgentOutput):
    questions: list[ResearchQuestion]
    objectives: list[str]
    hypotheses: list[Hypothesis]
    assumptions: list[str] = Field(default_factory=list)
