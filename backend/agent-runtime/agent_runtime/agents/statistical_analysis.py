"""Statistical and Experimental Analysis Agent schemas (blueprint Ch.12.9).

Governing rule: all numbers come from statistical_compute; the model chooses the function and explains, it never
writes code or calculates.
"""
from enum import StrEnum
from typing import Any

from pydantic import Field

from agent_runtime.schemas.common import AgentOutput, Strict


class VariableType(StrEnum):
    CONTINUOUS = "CONTINUOUS"
    ORDINAL = "ORDINAL"
    NOMINAL = "NOMINAL"
    BINARY = "BINARY"
    COUNT = "COUNT"


class VariableRole(StrEnum):
    OUTCOME = "OUTCOME"
    PREDICTOR = "PREDICTOR"
    COVARIATE = "COVARIATE"
    GROUPING = "GROUPING"


class Variable(Strict):
    name: str = Field(min_length=1, max_length=200)
    type: VariableType
    role: VariableRole


class StatisticalAnalysisInput(Strict):
    question: str = Field(min_length=10, max_length=4000)
    variables: list[Variable] = Field(min_length=1, max_length=50)
    design: str = Field(min_length=3, max_length=2000)
    data_file_id: str | None = None
    summary_statistics: dict[str, Any] | None = None


class AssumptionStatus(StrEnum):
    MET = "MET"
    VIOLATED = "VIOLATED"
    UNCHECKED = "UNCHECKED"
    NOT_APPLICABLE = "NOT_APPLICABLE"


class AssumptionCheck(Strict):
    assumption: str
    status: AssumptionStatus
    evidence: str | None = None  # e.g. the statistical_compute call that checked it


class TestRecommendation(Strict):
    test: str
    rationale: str
    assumptions: list[AssumptionCheck]
    alternatives: list[str] = Field(default_factory=list)


class ComputedResult(Strict):
    function: str
    parameters: dict[str, Any] = Field(default_factory=dict)
    result: dict[str, Any]
    tool_call_id: str  # the statistical_compute call that produced it


class StatisticalAnalysisOutput(AgentOutput):
    test_recommendation: TestRecommendation
    computed_results: list[ComputedResult] = Field(default_factory=list)
    interpretation: str
    chart_spec: dict[str, Any] | None = None  # Vega-Lite, validated by data_visualization
    multiple_comparisons_note: str | None = None
