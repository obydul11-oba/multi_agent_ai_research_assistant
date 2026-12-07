"""Research Methodology Agent schemas (blueprint Ch.12.7).

Governing rule: always presents at least one alternative with trade-offs and flags where ethics approval is likely.
"""
from enum import StrEnum

from pydantic import Field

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
    design: str
    rationale: str


class Alternative(Strict):
    approach: Approach
    design: str
    trade_offs: str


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
