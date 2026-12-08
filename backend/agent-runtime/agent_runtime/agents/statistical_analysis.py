"""Statistical and Experimental Analysis Agent (blueprint Ch.12.9).

Governing rule: all numbers come from statistical_compute; the model chooses the function and explains, it never
writes code or calculates.

What the platform enforces, whatever the model writes:

- ``computed_results`` is rebuilt from the successful statistical_compute calls of this run, in call order, with the
  tool's own function, arguments, result and warnings; result ids the model invented are dropped;
- every number in the summary, interpretation, rationale, notes and claims must match a number the tools returned,
  the person gave, a claim's own quoted evidence, or a conventional constant (0.05, 95 %...), allowing for
  rounding. Claims with other numbers
  become UNVERIFIED, and the numbers are listed as a limitation; the text is not rewritten;
- an assumption is MET or VIOLATED only when its ``evidence`` names a successful statistical_compute call
  (its call id); otherwise it is UNCHECKED;
- ``chart_spec`` is the spec of the last valid data_visualization call (data inlined by the platform), or null;
- several inferential tests without a correction get a multiple-comparisons note; causal wording on a design that
  is not described as randomised gets a limitation.
"""
import json
import math
import re
from enum import StrEnum
from typing import Any

from pydantic import Field

from agent_runtime.agents.base import BaseAgent
from agent_runtime.schemas.common import AgentOutput, FindingType, Strict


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
    evidence: str | None = None  # the call id of the statistical_compute call that checked it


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
    warnings: list[str] = Field(default_factory=list)


class StatisticalAnalysisOutput(AgentOutput):
    test_recommendation: TestRecommendation
    computed_results: list[ComputedResult] = Field(default_factory=list)
    interpretation: str
    chart_spec: dict[str, Any] | None = None  # Vega-Lite, from a valid data_visualization call
    multiple_comparisons_note: str | None = None


NO_COMPUTATION = ("No statistical_compute call succeeded, so no numbers were computed; the recommendation is "
                  "untested.")
CAUSAL_LIMITATION = ("The design is not described as randomised: read the results as associations, not as "
                     "causes.")
UNGROUNDED = "Numbers not produced by statistical_compute (treat them as unverified): "
#: Conventional constants that need no tool call: significance levels, confidence levels, power.
CONSTANTS = (0.05, 0.01, 0.001, 0.1, 0.2, 0.8, 0.9, 0.95, 0.99, 90, 95, 99, 80)
#: Functions that test a hypothesis (descriptive, assumption checks and planning are not counted).
INFERENTIAL = {"t_test_independent", "welch_t_test", "t_test_paired", "mann_whitney_u", "wilcoxon_signed_rank",
               "one_way_anova", "kruskal_wallis", "chi_square_independence", "fisher_exact", "pearson_correlation",
               "spearman_correlation", "linear_regression", "logistic_regression"}
_NUMBER = re.compile(r"(?<![\w.])[-+−]?(?:\d+(?:[.,]\d+)*|\.\d+)(?:[eE][-+]?\d+)?(?:\s?%)?")
_CAUSAL = re.compile(r"\b(caus(?:e|es|ed|ing)|leads? to|led to|results? in|due to|because of|impact of|"
                     r"improv(?:e|es|ed)|reduc(?:e|es|ed)|increas(?:e|es|ed) (?:the )?\w+)\b", re.I)
_RANDOMISED = re.compile(r"\b(randomi[sz]ed|randomly assigned|rct|controlled experiment|random assignment)\b", re.I)


def _numbers_in(value: Any, out: list[float]) -> None:
    if isinstance(value, bool):
        return
    if isinstance(value, (int, float)):
        if math.isfinite(value):
            out.append(float(value))
    elif isinstance(value, str):
        out += [v for v, _ in numbers(value)]
    elif isinstance(value, dict):
        for v in value.values():
            _numbers_in(v, out)
    elif isinstance(value, list):
        for v in value:
            _numbers_in(v, out)


def numbers(text: str) -> list[tuple[float, str]]:
    """Numbers written in ``text`` with their spelling; thousands separators and a percent sign are understood."""
    out = []
    for m in _NUMBER.finditer(text):
        raw = m.group(0).replace("−", "-").replace(" ", "")
        body = raw.rstrip("%")
        if body.count(",") and "." not in body and re.fullmatch(r"[-+]?\d{1,3}(,\d{3})+", body):
            body = body.replace(",", "")
        elif "," in body:
            continue   # a list like 1,2 is not one number
        try:
            out.append((float(body), raw))
        except ValueError:
            continue
    return out


def _tolerance(raw: str) -> float:
    """Half a unit in the last written digit: 0.03 covers 0.025-0.035; 9.6e-05 covers 9.55e-05-9.65e-05."""
    body = raw.rstrip("%").lstrip("+-").lower()
    mantissa, _, exp = body.partition("e")
    decimals = len(mantissa.split(".", 1)[1]) if "." in mantissa else 0
    return 0.5 * 10 ** (int(exp or 0) - decimals) + 1e-12


def grounded(value: float, raw: str, known: list[float]) -> bool:
    """Equal to a known number once rounded as written (a percentage also as a fraction; the sign is ignored)."""
    body = raw.rstrip("%").lstrip("+-")
    if body.isdigit() and abs(value) <= 10:
        return True   # small counts (two groups, three tests) are part of the prose
    tol = _tolerance(raw)
    candidates = [(abs(value), tol)]
    if raw.endswith("%"):
        candidates.append((abs(value) / 100, tol / 100))
    return any(abs(c - abs(k)) <= t for k in (*known, *CONSTANTS) for c, t in candidates)


class StatisticalAnalysisAgent(BaseAgent):
    input_model = StatisticalAnalysisInput
    output_model = StatisticalAnalysisOutput
    #: Works from the data file and tools; documents are optional context.
    needs_passages = False

    def retrieval_queries(self, data: StatisticalAnalysisInput) -> list[str]:
        names = " ".join(v.name for v in data.variables)
        return list(dict.fromkeys([data.question, f"{names} statistical analysis", data.design[:300]]))

    def tool_limits(self, data: StatisticalAnalysisInput) -> dict[str, int]:
        tools = dict(self.config.tools)
        if not data.data_file_id:
            tools.pop("data_visualization", None)   # charts are drawn from a data file only
        return tools

    def task_prompt(self, data: StatisticalAnalysisInput) -> str:
        variables = [v.model_dump(mode="json") for v in data.variables]
        lines = [f"Question: {data.question}", f"Design: {data.design}", f"Variables: {json.dumps(variables)}"]
        if data.data_file_id:
            lines.append(f"Data file: {data.data_file_id}")
            how = ("Pass data_file_id and column names to statistical_compute. Start with descriptive statistics,"
                   " check the assumptions of the test you recommend (for example shapiro_wilk, levene), then run the"
                   " test. You may draw one chart with data_visualization (bar, line, point or boxplot of columns of"
                   " the file); the platform fills in the data.")
        else:
            how = ("There is no data file: recommend the test, and use statistical_compute only with numbers the"
                   " person gave (parameters a and b) or for power and sample size.")
        if data.summary_statistics:
            lines.append(f"Summary statistics given by the person: {json.dumps(data.summary_statistics)[:4000]}")
        return ("\n".join(lines) + "\n" + how
                + " Every number you write must come from a statistical_compute result in this run: never calculate"
                " or estimate numbers yourself, and never write code. List each result in computed_results with"
                " its tool_call_id. For each assumption give the call id that checked it as evidence, or mark it"
                " UNCHECKED. Correct for multiple comparisons when you run several tests. Claims about the results"
                " are INTERPRETATION claims. Do not claim causation unless the design is randomised.")

    def verify_tools(self, output: StatisticalAnalysisOutput, tool_records: list[dict],
                     data: StatisticalAnalysisInput) -> tuple[StatisticalAnalysisOutput, list[str]]:
        notes: list[str] = []
        limitations = list(output.limitations)
        stat = [r for r in tool_records if r.get("tool_id") == "statistical_compute" and r.get("outcome") == "OK"]
        by_id = {r.get("call_id"): r for r in stat if r.get("call_id")}

        # 1. Computed results: exactly the tool's successful calls.
        invented = [c.tool_call_id for c in output.computed_results if c.tool_call_id not in by_id]
        if invented:
            notes.append(f"dropped {len(invented)} computed result(s) that no statistical_compute call produced")
        results = []
        for r in stat:
            args, body = r.get("arguments") or {}, r.get("data") or {}
            results.append(ComputedResult(
                function=body.get("function") or args.get("function", ""),
                parameters={k: v for k, v in args.items() if k != "function"},
                result=body.get("result") or {}, tool_call_id=r.get("call_id") or "",
                warnings=body.get("warnings") or []))
        if not results and NO_COMPUTATION not in limitations:
            limitations.append(NO_COMPUTATION)

        # 2. Assumptions need a successful call as evidence.
        rec = output.test_recommendation
        checks = []
        for a in rec.assumptions:
            if a.status in (AssumptionStatus.MET, AssumptionStatus.VIOLATED) and not (
                    a.evidence and any(cid and cid in a.evidence for cid in by_id)):
                notes.append(f"assumption marked UNCHECKED, no compute call backs it: {a.assumption[:60]}")
                a = a.model_copy(update={"status": AssumptionStatus.UNCHECKED})
            checks.append(a)
        rec = rec.model_copy(update={"assumptions": checks})

        # 3. Numbers must come from the tools, the person or conventional constants.
        known: list[float] = []
        for r in stat:
            _numbers_in(r.get("data"), known)
            _numbers_in(r.get("arguments"), known)
        _numbers_in(data.summary_statistics or {}, known)
        _numbers_in([data.question, data.design], known)
        for r in tool_records:
            if r.get("tool_id") == "data_visualization" and r.get("outcome") == "OK":
                _numbers_in(((r.get("data") or {}).get("spec") or {}).get("data"), known)

        def bad(text: str | None, quotes: list[str] = ()) -> list[str]:
            also: list[float] = []
            _numbers_in(list(quotes), also)   # a quoted source states its own numbers
            return [raw for v, raw in numbers(text or "") if not grounded(v, raw, known + also)]

        ungrounded: list[str] = []
        for text in (output.summary, output.interpretation, rec.rationale, output.multiple_comparisons_note):
            ungrounded += bad(text)
        claims = []
        for c in output.claims:
            wrong = bad(c.statement, [e.quote for e in c.evidence])
            if wrong:
                ungrounded += wrong
                if c.finding_type != FindingType.HYPOTHESIS and c.finding_type != FindingType.UNVERIFIED:
                    notes.append(f"downgraded to UNVERIFIED (number not computed): {c.statement[:60]}")
                    c = c.model_copy(update={"finding_type": FindingType.UNVERIFIED})
            claims.append(c)
        ungrounded = list(dict.fromkeys(ungrounded))
        if ungrounded:
            limitations.append(UNGROUNDED + ", ".join(ungrounded[:20]) + ".")

        # 4. The chart is the platform-built spec of the last valid data_visualization call.
        charts = [r for r in tool_records if r.get("tool_id") == "data_visualization" and r.get("outcome") == "OK"
                  and (r.get("data") or {}).get("valid")]
        chart = charts[-1]["data"]["spec"] if charts else None
        if output.chart_spec is not None and chart is None:
            notes.append("chart_spec removed: no valid data_visualization call produced it")
        elif chart is not None and output.chart_spec != chart:
            notes.append("chart_spec replaced by the platform-validated spec")

        # 5. Multiple comparisons and causal wording.
        note = output.multiple_comparisons_note
        tests = [r for r in results if r.function in INFERENTIAL]
        corrected = any(r.function == "multiple_comparison_correction" for r in results)
        if len(tests) >= 2 and not corrected and not note:
            note = (f"{len(tests)} hypothesis tests were run on the same data without a correction for multiple "
                    "comparisons; a correction (for example Holm) is advised before reading the p-values.")
            notes.append("multiple-comparisons note added by the platform")
        prose = " ".join([output.summary, output.interpretation] + [c.statement for c in claims])
        if _CAUSAL.search(prose) and not _RANDOMISED.search(data.design) and CAUSAL_LIMITATION not in limitations:
            limitations.append(CAUSAL_LIMITATION)
            notes.append("causal wording on a design not described as randomised")

        return output.model_copy(update={"computed_results": results, "test_recommendation": rec,
                                         "claims": claims, "limitations": limitations, "chart_spec": chart,
                                         "multiple_comparisons_note": note}), notes
