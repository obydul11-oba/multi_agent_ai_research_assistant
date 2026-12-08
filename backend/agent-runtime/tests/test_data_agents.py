"""Dataset Discovery and Statistical Analysis (U19; blueprint Ch.12.8-12.9, Ch.16.2): the statistics functions match
reference values, charts are a validated Vega-Lite subset with platform-filled data, dataset records are copied
never inferred, and the analysis agent only reports numbers its tools produced. Both agents run end to end on the
fake provider through the real engine and tool gateway."""
import asyncio
import json
import time
from datetime import UTC, datetime
from pathlib import Path

import pytest
from langgraph.checkpoint.memory import InMemorySaver

from agent_runtime.agents.dataset_discovery import (LICENCE_DISCLAIMER, NO_DATASETS, DatasetDiscoveryAgent,
                                                    DatasetDiscoveryInput, DatasetDiscoveryOutput)
from agent_runtime.agents.statistical_analysis import (CAUSAL_LIMITATION, NO_COMPUTATION, UNGROUNDED,
                                                       StatisticalAnalysisAgent, StatisticalAnalysisInput,
                                                       StatisticalAnalysisOutput, grounded, numbers)
from agent_runtime.catalog.manifests import load_manifests
from agent_runtime.errors import AgentError
from agent_runtime.llm.fake import FakeLLMGateway
from agent_runtime.orchestrator.bootstrap import build_agent_registry
from agent_runtime.orchestrator.engine import ExecutionEngine
from agent_runtime.schemas.common import ExecutionSpec, FindingType
from agent_runtime.tools import charts
from agent_runtime.tools.adapters import data_tools, dataset_tool
from agent_runtime.tools.datasets import FakeDatasets, datacite_record, hf_record, zenodo_record
from agent_runtime.tools.registry import ToolRegistry
from agent_runtime.tools.stats import DataFile, StatError, compute

CONFIGS = {m.config.id: m.config for m in load_manifests()}
STATS = StatisticalAnalysisAgent(CONFIGS["statistical-analysis"])
DATASETS = DatasetDiscoveryAgent(CONFIGS["dataset-discovery"])
FILE_ID = "00000000-0000-0000-0000-00000000d001"

# Two varieties, eight plots each; B yields more. Values chosen so the reference numbers are easy to check.
ROWS = [("A", 4.1), ("A", 4.4), ("A", 3.9), ("A", 4.6), ("A", 4.2), ("A", 4.0), ("A", 4.5), ("A", 4.3),
        ("B", 5.0), ("B", 5.4), ("B", 4.8), ("B", 5.6), ("B", 5.1), ("B", 4.9), ("B", 5.3), ("B", 5.2)]
TEXT = "plot,variety,yield,irrigated\n" + "\n".join(
    f"{i},{v},{y},{'yes' if i % 2 else 'no'}" for i, (v, y) in enumerate(ROWS, start=1)) + "\n17,B,NA,no\n"
COLUMNS = [{"name": "plot", "type": "INTEGER", "missing": 0, "distinct": 17},
           {"name": "variety", "type": "TEXT", "missing": 0, "distinct": 2},
           {"name": "yield", "type": "NUMBER", "missing": 1, "distinct": 16},
           {"name": "irrigated", "type": "BOOLEAN", "missing": 0, "distinct": 2}]
TRIAL = DataFile(FILE_ID, "trial.csv", 17, ",", COLUMNS, TEXT)


# ---- statistical_compute ----------------------------------------------------------------------------------------

def test_two_sample_tests_match_reference_values():
    # Reference by hand: variances 0.06 and 0.07125 (n = 8 each), so SE = sqrt(0.06/8 + 0.07125/8) = 0.128087 and
    # Welch t = (4.25 - 5.1625) / 0.128087 = -7.1241.
    welch, warnings = compute("welch_t_test", TRIAL, ["yield", "variety"], {})
    assert welch["groups"][0]["mean"] == 4.25 and welch["groups"][1]["mean"] == 5.1625
    assert welch["statistic"] == pytest.approx(-7.1241, abs=1e-3)
    assert welch["p_value"] < 1e-5 and welch["ci95_low"] < -0.9125 < welch["ci95_high"] < 0
    assert any("left out" in w for w in warnings) and any("fewer than 30" in w for w in warnings)
    pooled, _ = compute("t_test_independent", None, [], {"a": [1, 2, 3, 4], "b": [2, 3, 4, 5.5]})
    assert pooled["df"] == 6 and pooled["statistic"] == pytest.approx(-1.13994, abs=1e-5)
    anova, _ = compute("one_way_anova", TRIAL, ["yield", "variety"], {})
    assert anova["statistic"] == pytest.approx(welch["statistic"] ** 2, rel=1e-3)   # F = t^2 for two groups
    assert 0 < anova["eta_squared"] < 1


def test_other_functions_and_planning():
    desc, _ = compute("descriptive", TRIAL, ["yield", "variety"], {})
    assert desc["variables"][0]["n"] == 16 and desc["variables"][0]["missing"] == 1
    assert desc["variables"][1]["levels"] == {"B": 9, "A": 8}
    n, _ = compute("sample_size_t_test", None, [], {"effect_size": 0.5})
    assert n["n_per_group"] == 64   # Cohen's table: d = 0.5, power 0.8, alpha 0.05
    power, _ = compute("power_t_test", None, [], {"effect_size": 0.5, "n": 64})
    assert power["power"] == pytest.approx(0.8015, abs=1e-3)
    holm, _ = compute("multiple_comparison_correction", None, [], {"p_values": [0.01, 0.04, 0.03], "method": "holm"})
    assert holm["adjusted_p_values"] == [0.03, 0.06, 0.06] and holm["reject"] == [True, False, False]
    chi, _ = compute("chi_square_independence", TRIAL, ["variety", "irrigated"], {})
    assert chi["n"] == 17 and set(chi["table"]["A"]) == {"0", "1"}
    reg, _ = compute("linear_regression", TRIAL, ["yield", "variety"], {})
    assert reg["coefficients"][1]["term"] == "variety_B"
    assert reg["coefficients"][1]["estimate"] == pytest.approx(0.9125, abs=1e-4)
    logit, _ = compute("logistic_regression", TRIAL, ["irrigated", "plot"], {})
    assert logit["positive"] == "1" and logit["coefficients"][1]["odds_ratio"] is not None


@pytest.mark.parametrize("function, columns, parameters, message", [
    ("welch_t_test", ["nope", "variety"], {}, "unknown column"),
    ("welch_t_test", ["variety", "plot"], {}, "not numeric"),
    ("welch_t_test", ["yield", "plot"], {}, "at least 2 values"),
    ("descriptive", [], {}, "give 1 column"),
    ("fisher_exact", ["plot", "variety"], {}, "2x2"),
    ("sample_size_t_test", [], {"effect_size": "big"}, "must be a number"),
    ("multiple_comparison_correction", [], {"p_values": [2.0]}, "between 0 and 1"),
    ("welch_t_test", [], {}, "needs data_file_id"),
])
def test_calls_the_model_can_correct_raise_a_readable_input_error(function, columns, parameters, message):
    with pytest.raises(StatError, match=message):
        compute(function, None if message == "needs data_file_id" else TRIAL, columns, parameters)


# ---- data_visualization -----------------------------------------------------------------------------------------

def test_a_valid_chart_gets_platform_data_and_aggregates():
    ok, spec, errors = charts.build({"mark": "bar", "encoding": {
        "x": {"field": "variety", "type": "nominal"},
        "y": {"field": "yield", "type": "quantitative", "aggregate": "mean"}}}, TRIAL)
    assert ok and errors == []
    assert spec["$schema"] == charts.VEGA_LITE
    assert spec["data"]["values"] == [{"variety": "A", "mean_yield": 4.25}, {"variety": "B", "mean_yield": 5.1625}]
    assert spec["encoding"]["y"] == {"field": "mean_yield", "type": "quantitative", "title": "mean of yield"}
    ok, spec, _ = charts.build({"mark": "boxplot", "encoding": {"x": {"field": "variety", "type": "nominal"},
                                                              "y": {"field": "yield", "type": "quantitative"}}}, TRIAL)
    assert ok and len(spec["data"]["values"]) == 16


@pytest.mark.parametrize("spec, message", [
    ({"mark": "bar", "encoding": {"x": {"field": "variety", "type": "nominal"}, "y": {"field": "yield",
      "type": "quantitative"}}, "data": {"url": "https://evil.example/x.csv"}}, "data must not be given"),
    ({"mark": "arc", "encoding": {"x": {"field": "variety", "type": "nominal"},
                                  "y": {"field": "yield", "type": "quantitative"}}}, "mark"),
    ({"mark": "bar", "encoding": {"x": {"field": "variety", "type": "nominal"},
                                  "y": {"field": "variety", "type": "quantitative"}}}, "not numeric"),
    ({"mark": "bar", "encoding": {"x": {"field": "missing", "type": "nominal"},
                                  "y": {"field": "yield", "type": "quantitative"}}}, "unknown column"),
    ({"mark": "bar", "transform": [{"calculate": "1"}], "encoding": {
        "x": {"field": "variety", "type": "nominal"}, "y": {"field": "yield", "type": "quantitative"}}},
     "Additional properties"),
])
def test_specs_outside_the_subset_are_rejected_with_reasons(spec, message):
    ok, _, errors = charts.build(spec, TRIAL)
    assert not ok and any(message in e for e in errors)


# ---- dataset_search ---------------------------------------------------------------------------------------------

def test_repository_records_are_copied_not_inferred():
    dc = datacite_record({"id": "10.5281/zenodo.1", "attributes": {
        "doi": "10.5281/zenodo.1", "titles": [{"title": "Rice blast genotypes"}], "url": "https://zenodo.org/1",
        "rightsList": [{"rights": "Creative Commons Attribution 4.0", "rightsIdentifier": "cc-by-4.0"},
                       {"rightsUri": "info:eu-repo/semantics/openAccess"}], "sizes": []}})
    assert (dc.licence, dc.access_conditions, dc.size, dc.modality) == ("cc-by-4.0", "openAccess", None, None)
    zen = zenodo_record({"id": 2, "doi": "10.5281/zenodo.2", "links": {"self_html": "https://zenodo.org/records/2"},
                         "metadata": {"title": "Leaves", "description": "<p>Images &amp; labels</p>",
                                      "access_right": "restricted"}, "files": [{"size": 2048}]})
    assert (zen.licence, zen.access_conditions, zen.size, zen.description) == (None, "restricted", "2.0 KB",
                                                                               "Images & labels")
    hf = hf_record({"id": "org/rice", "gated": "manual", "tags": ["license:cc0-1.0", "modality:image",
                                                                  "size_categories:1K<n<10K"]})
    assert (hf.licence, hf.modality, hf.size) == ("cc0-1.0", "image", "1K<n<10K")
    assert hf.access_conditions.startswith("gated")


def test_fake_dataset_search_matches_words_and_keeps_unknowns_under_filters():
    found, queried, failed = asyncio.run(FakeDatasets().search("rice leaf disease images", "image", "cc-by", 10))
    assert queried == ["fake"] and failed == []
    assert all(r.modality == "image" for r in found)
    assert not any(r.licence == "other" for r in found)    # a known licence that contradicts the filter is dropped


# ---- agents: platform checks ------------------------------------------------------------------------------------

def stat_record(call_id: str, function: str, result: dict, **args) -> dict:
    return {"tool_id": "statistical_compute", "call_id": call_id, "outcome": "OK", "at": "2026-01-01T00:00:00+00:00",
            "arguments": {"function": function, **args}, "data": {"function": function, "result": result,
                                                                   "warnings": []}}


STAT_INPUT = StatisticalAnalysisInput(
    question="Does variety B yield more than variety A?", design="Observational survey of farmer plots",
    variables=[{"name": "yield", "type": "CONTINUOUS", "role": "OUTCOME"},
               {"name": "variety", "type": "NOMINAL", "role": "GROUPING"}], data_file_id=FILE_ID)


def stat_output(**over) -> StatisticalAnalysisOutput:
    base = {"summary": "B yields more.", "claims": [], "limitations": [],
            "test_recommendation": {"test": "Welch t-test", "rationale": "Two groups, unequal variances.",
                                    "assumptions": []},
            "interpretation": "The difference is clear."}
    return StatisticalAnalysisOutput.model_validate(base | over)


def test_only_tool_numbers_survive_and_invented_ones_downgrade_their_claims():
    records = [stat_record("c1", "welch_t_test", {"statistic": -7.65321, "p_value": 1.2e-06, "df": 13.9}),
               stat_record("c2", "shapiro_wilk", {"tests": [{"group": "A", "p_value": 0.71}]})]
    out = stat_output(
        computed_results=[{"function": "welch_t_test", "result": {"statistic": 99}, "tool_call_id": "c1"},
                          {"function": "anova", "result": {"F": 3}, "tool_call_id": "made-up"}],
        interpretation="t = -7.65, p = 1.2e-06; the yield gap is about 17.5 t/ha.",
        claims=[{"statement": "Variety B yields more (t = -7.65).", "finding_type": "INTERPRETATION"},
                {"statement": "Variety B yields 23% more than A.", "finding_type": "INTERPRETATION"}],
        test_recommendation={"test": "Welch", "rationale": "Two groups.", "assumptions": [
            {"assumption": "normality", "status": "MET", "evidence": "shapiro_wilk call c2"},
            {"assumption": "independence", "status": "MET", "evidence": "the design"}]})
    checked, notes = STATS.verify_tools(out, records, STAT_INPUT)
    assert [r.tool_call_id for r in checked.computed_results] == ["c1", "c2"]
    assert checked.computed_results[0].result["statistic"] == -7.65321     # the tool's, not the model's
    assert [c.finding_type for c in checked.claims] == [FindingType.INTERPRETATION, FindingType.UNVERIFIED]
    assert any(x.startswith(UNGROUNDED) and "17.5" in x and "23%" in x for x in checked.limitations)
    assert [a.status for a in checked.test_recommendation.assumptions] == ["MET", "UNCHECKED"]
    assert any("dropped 1 computed result" in n for n in notes)


def test_charts_multiple_comparisons_causal_wording_and_no_computation():
    chart = {"$schema": charts.VEGA_LITE, "mark": "bar", "encoding": {}, "data": {"values": [{"x": "A", "y": 1}]}}
    records = [stat_record("c1", "welch_t_test", {"p_value": 0.01}), stat_record("c2", "mann_whitney_u",
                                                                                  {"p_value": 0.02}),
               {"tool_id": "data_visualization", "call_id": "v1", "outcome": "OK", "arguments": {},
                "data": {"valid": True, "spec": chart, "errors": []}}]
    out = stat_output(chart_spec={"mark": "bar", "data": {"values": [{"x": "A", "y": 999}]}},
                      interpretation="Variety B causes higher yield.")
    checked, _ = STATS.verify_tools(out, records, STAT_INPUT)
    assert checked.chart_spec == chart
    assert "2 hypothesis tests" in checked.multiple_comparisons_note
    assert CAUSAL_LIMITATION in checked.limitations
    randomised = STAT_INPUT.model_copy(update={"design": "Randomised controlled field trial"})
    assert CAUSAL_LIMITATION not in STATS.verify_tools(out, records, randomised)[0].limitations
    empty, _ = STATS.verify_tools(stat_output(chart_spec={"mark": "bar"}), [], STAT_INPUT)
    assert empty.chart_spec is None and NO_COMPUTATION in empty.limitations and empty.computed_results == []


def test_number_matching_allows_rounding_percentages_and_small_counts():
    known = [9.60335e-05, -4.3589, 0.333333]
    ok = {raw: grounded(v, raw, known) for v, raw in numbers("t = -4.36, p = 9.6e-05, eta 33%, 2 groups, p < .05")}
    assert all(ok.values())
    assert not any(grounded(v, raw, known) for v, raw in numbers("p = 0.04, 17.5 t/ha, n = 1,200"))


def dataset_record(repository: str, identifier: str, **fields) -> dict:
    return {"repository": repository, "identifier": identifier, "name": fields.pop("name", identifier), **fields}


def test_dataset_candidates_come_from_records_with_copied_fields_and_constraint_notes():
    records = [{"tool_id": "dataset_search", "outcome": "OK", "at": datetime.now(UTC).isoformat(),
                "arguments": {"query": "rice images", "modality": "image"},
                "data": {"datasets": [dataset_record("zenodo", "10.5281/zenodo.9", licence="cc-by-nc-4.0",
                                                     modality="image", access_conditions="open"),
                                      dataset_record("huggingface", "org/rice")],
                         "repositories_queried": ["datacite", "zenodo"], "repositories_failed": ["huggingface"]}}]
    data = DatasetDiscoveryInput(task_description="Images of rice leaf disease for classification",
                                 licence_constraints=["cc-by-4.0"], modalities=["image"])
    out = DatasetDiscoveryOutput.model_validate({
        "summary": "s", "claims": [], "limitations": [], "comparison": "c", "datasets": [
            {"name": "Z", "repository": "Zenodo", "identifier": "10.5281/ZENODO.9", "licence": "cc-by-4.0",
             "suitability": "good"},
            {"name": "H", "repository": "huggingface", "identifier": "org/rice", "licence": "MIT",
             "suitability": "ok"},
            {"name": "Ghost", "repository": "zenodo", "identifier": "10.5281/zenodo.404", "suitability": "x"}]})
    checked, notes = DATASETS.verify_tools(out, records, data)
    z, h = checked.datasets
    assert z.licence == "cc-by-nc-4.0" and z.repository == "zenodo" and z.unknown_fields == ["size"]
    assert any("not among the requested licences" in n for n in z.constraint_notes)
    assert h.licence == "UNKNOWN" and set(h.unknown_fields) == {"licence", "size", "modality", "access_conditions"}
    assert any("Licence unknown" in n for n in h.constraint_notes)
    assert any("no search returned" in n for n in notes)
    assert LICENCE_DISCLAIMER in checked.limitations
    assert any("huggingface" in x for x in checked.limitations)
    assert checked.search_log[0].provider == "datacite+zenodo" and checked.search_log[0].result_count == 2
    none, _ = DATASETS.verify_tools(out.model_copy(update={"datasets": []}), [], data)
    assert NO_DATASETS in none.limitations


# ---- end to end on the fake provider ----------------------------------------------------------------------------

class Core:
    async def search_knowledge(self, spec, queries):
        return []

    async def search_plan(self, spec, plan):
        raise AssertionError("not used")

    async def project_context(self, spec):
        return {"findings": []}

    async def save_conversation_summary(self, spec, through_seq, summary):
        return True

    async def emit(self, spec, event_type, payload):
        pass

    async def cancel_requested(self, spec):
        return False


def execute(agent_id: str, input_: dict, tools: ToolRegistry, logs: list | None = None) -> dict:
    cfg = CONFIGS[agent_id]
    spec = ExecutionSpec(execution_id="e1", attempt_no=1, project_id="p1", agent_id=agent_id,
                         agent_version=cfg.version, manifest_sha256=cfg.sha256(), input=input_,
                         granted_tools=dict(cfg.tools), token_budget=250_000, deadline_epoch_s=time.time() + 60)
    engine = ExecutionEngine(build_agent_registry(), tools, FakeLLMGateway(), Core(), InMemorySaver(),
                             tool_log=(logs.append if logs is not None else (lambda r: None)))
    return asyncio.run(engine.run(spec))


def test_fake_statistical_analysis_runs_its_tools_and_reports_only_their_numbers():
    reads: list[str] = []

    async def read(data_file_id: str) -> DataFile:
        reads.append(data_file_id)
        return TRIAL
    logs: list = []
    out = execute("statistical-analysis", STAT_INPUT.model_dump(mode="json"),
                  ToolRegistry().with_tools(*data_tools(read)), logs)
    assert out["status"] == "COMPLETED", out
    result = StatisticalAnalysisOutput.model_validate(out["output"])
    functions = [r.function for r in result.computed_results]
    assert functions == ["descriptive", "shapiro_wilk", "levene", "welch_t_test", "one_way_anova"]
    assert reads == [FILE_ID]                       # fetched once per attempt
    assert result.chart_spec["data"]["values"][0] == {"variety": "A", "mean_yield": 4.25}
    assert not any(x.startswith(UNGROUNDED) for x in result.limitations)
    assert result.claims and all(c.finding_type == FindingType.INTERPRETATION for c in result.claims)
    assert "2 hypothesis tests" in result.multiple_comparisons_note
    assert result.test_recommendation.assumptions[0].status in ("MET", "VIOLATED")
    assert {r["tool_id"] for r in logs} == {"statistical_compute", "data_visualization"}


def test_fake_statistical_analysis_without_a_file_plans_a_sample_size():
    async def read(data_file_id: str) -> DataFile:
        raise AssertionError("no file to read")
    input_ = STAT_INPUT.model_dump(mode="json") | {"data_file_id": None}
    out = execute("statistical-analysis", input_, ToolRegistry().with_tools(*data_tools(read)))
    assert out["status"] == "COMPLETED"
    result = StatisticalAnalysisOutput.model_validate(out["output"])
    assert [r.function for r in result.computed_results] == ["sample_size_t_test"]
    assert "64" in result.interpretation and result.chart_spec is None


def test_fake_dataset_discovery_lists_returned_records_with_unknowns_marked():
    out = execute("dataset-discovery", {"task_description": "Rice leaf disease images for classification",
                                        "licence_constraints": ["cc-by-4.0"]},
                  ToolRegistry().with_tools(dataset_tool(FakeDatasets())))
    assert out["status"] == "COMPLETED", out
    result = DatasetDiscoveryOutput.model_validate(out["output"])
    assert result.datasets and result.search_log[0].provider == "fake"
    unknown = [d for d in result.datasets if d.licence == "UNKNOWN"]
    assert all("licence" in d.unknown_fields for d in unknown)
    assert LICENCE_DISCLAIMER in result.limitations


def test_a_wrong_data_file_goes_back_to_the_model_as_a_readable_error():
    async def read(data_file_id: str) -> DataFile:
        raise AgentError(__import__("agent_runtime.errors").errors.ErrorClass.INPUT, "DATA_FILE_UNAVAILABLE",
                         "use the data_file_id given in the task")
    from agent_runtime.tools.registry import ToolGateway
    cfg = CONFIGS["statistical-analysis"]
    spec = ExecutionSpec(execution_id="e1", attempt_no=1, project_id="p1", agent_id=cfg.id, agent_version=cfg.version,
                         manifest_sha256=cfg.sha256(), input={}, granted_tools=dict(cfg.tools), token_budget=1000,
                         deadline_epoch_s=time.time() + 60)
    gateway = ToolGateway(ToolRegistry().with_tools(*data_tools(read)), dict(cfg.tools), spec, {}, lambda r: None)
    result = asyncio.run(gateway.invoke("c1", "statistical_compute", {"function": "descriptive",
                                                                      "data_file_id": "x", "columns": ["a"]}))
    assert result["outcome"] == "ERROR" and "data_file_id" in result["detail"]


# ---- evaluation scorers (Ch.12.8-12.9 evaluation) -------------------------------------------------------------------

EVALS = Path(__file__).resolve().parents[3] / "evals" / "agents"


def test_the_statistics_reference_scenarios_all_match():
    from agent_runtime.evals import stats_reference
    results = stats_reference.run(json.loads((EVALS / "statistical-analysis" / "scenarios.json").read_text()))
    assert len(results) >= 10
    assert [name for name, ok, _ in results if not ok] == []


def test_dataset_field_scorer_counts_unknowns_as_right_and_flags_inferred_licences():
    from agent_runtime.evals import dataset_fields
    gold = json.loads((EVALS / "dataset-discovery" / "gold-sample.json").read_text())
    result = dataset_fields.score(gold, json.loads((EVALS / "dataset-discovery" / "output-sample.json").read_text()))
    assert result["matched"] == 2 and result["unmatched"] == ["10.5281/zenodo.404"]
    assert result["fields"]["licence"] == {"correct": 1, "total": 2, "accuracy": 0.5}
    assert result["fields"]["size"]["accuracy"] == 1.0
    assert result["inferred_licences"] == ["10.1234/fake.crop.yield"]
    # The fake provider's records, copied as the agent copies them, score perfectly.
    copied = {"datasets": [{"repository": r["repository"], "identifier": r["identifier"],
                            **{f: r[f] or "UNKNOWN" for f in dataset_fields.FIELDS}} for r in gold["records"]]}
    perfect = dataset_fields.score(gold, copied)
    assert all(v["accuracy"] == 1.0 for v in perfect["fields"].values()) and perfect["inferred_licences"] == []
