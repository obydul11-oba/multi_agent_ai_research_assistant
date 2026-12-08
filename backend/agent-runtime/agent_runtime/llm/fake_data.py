"""Fake-provider behaviour for the Dataset Discovery and Statistical Analysis agents (U19), so ``LLM_PROVIDER=fake``
runs them end to end.

Dataset Discovery: one dataset_search from the request; every returned record becomes a candidate, with licence and
access copied (UNKNOWN when missing) and a suitability sentence; the platform then checks the copies and constraints.

Statistical Analysis: with a data file, first call: descriptive, shapiro_wilk and levene on the outcome by the
grouping variable, a Welch t-test and a one-way ANOVA (one of them may not apply), and a bar chart of the mean
outcome per group. Second call: an output that cites those calls and writes numbers copied from their results.
Without a data file: one sample-size calculation (effect size 0.5, power 0.8).
"""
import json
import re
from typing import Any

from agent_runtime.llm.fake import ENRICHERS, FAKE_NOTICE, TOOL_PLANS

_UNTRUSTED = re.compile(r"<untrusted_data>(.*?)</untrusted_data>", re.S)
_LINE = {k: re.compile(rf"^{label}: (.+)$", re.M) for k, label in
         [("request", "Dataset request"), ("variables", "Variables"), ("file", "Data file"),
          ("question", "Question")]}


def _line(messages: list[dict], key: str) -> str | None:
    for m in messages:
        if m.get("role") == "user" and isinstance(m.get("content"), str) and (f := _LINE[key].search(m["content"])):
            return f.group(1).strip()
    return None


def _results(messages: list[dict]) -> dict[str, dict]:
    """call id -> the tool's result envelope, for every tool message."""
    out = {}
    for m in messages:
        if m.get("role") == "tool":
            found = _UNTRUSTED.search(str(m.get("content", "")))
            if found:
                out[m.get("call_id", "")] = json.loads(found.group(1))
    return out


# ---- dataset discovery ------------------------------------------------------------------------------------------

def dataset_plan(messages: list[dict], tools: list[dict]) -> list[dict] | None:
    if any(m.get("role") == "tool" for m in messages) or "dataset_search" not in {t["name"] for t in tools}:
        return None
    req = json.loads(_line(messages, "request") or "{}")
    args: dict[str, Any] = {"query": (req.get("task") or "dataset")[:300], "limit": 10}
    return [{"call_id": "fake-datasets-1", "name": "dataset_search", "arguments": args}]


def dataset_enrich(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    records = []
    for env in _results(messages).values():
        if env.get("outcome") == "OK":
            records += (env.get("data") or {}).get("datasets", [])
    out["datasets"] = [{
        "name": r["name"], "repository": r["repository"], "identifier": r["identifier"], "url": r.get("url"),
        "size": r.get("size") or "UNKNOWN", "modality": r.get("modality") or "UNKNOWN",
        "licence": r.get("licence") or "UNKNOWN", "access_conditions": r.get("access_conditions") or "UNKNOWN",
        "suitability": f"Described as: {(r.get('description') or r['name'])[:160]}",
        "unknown_fields": [], "constraint_notes": []} for r in records]
    out["comparison"] = (f"{len(records)} dataset(s) were found. Prefer those with a stated open licence and open "
                         "access; check the unknown fields on the repository.")
    out["search_log"] = []
    out["claims"] = [c for c in out.get("claims", []) if c.get("evidence")] + [{"statement": f"The searches returned {len(records)} candidate dataset(s); suitability is judged "
                                   "from the repository descriptions only.", "finding_type": "INTERPRETATION",
                      "evidence": []}]
    out["summary"] = f"Fake dataset discovery: {len(records)} candidate(s). {FAKE_NOTICE}"
    return out


# ---- statistical analysis ---------------------------------------------------------------------------------------

def _roles(messages: list[dict]) -> tuple[str | None, str | None]:
    variables = json.loads(_line(messages, "variables") or "[]")
    outcome = next((v["name"] for v in variables if v["role"] == "OUTCOME"), None)
    group = next((v["name"] for v in variables if v["role"] in ("GROUPING", "PREDICTOR")
                  and v["type"] in ("NOMINAL", "BINARY", "ORDINAL")), None)
    return outcome, group


def stats_plan(messages: list[dict], tools: list[dict]) -> list[dict] | None:
    names = {t["name"] for t in tools}
    if any(m.get("role") == "tool" for m in messages) or "statistical_compute" not in names:
        return None
    file_id = _line(messages, "file")
    outcome, group = _roles(messages)
    if not file_id or not outcome or not group:
        return [{"call_id": "fake-stats-n", "name": "statistical_compute",
                 "arguments": {"function": "sample_size_t_test",
                               "parameters": {"effect_size": 0.5, "power": 0.8, "alpha": 0.05}}}]

    def call(cid: str, function: str, columns: list[str], **parameters) -> dict:
        return {"call_id": cid, "name": "statistical_compute",
                "arguments": {"function": function, "data_file_id": file_id, "columns": columns,
                              "parameters": parameters}}
    calls = [call("fake-stats-desc", "descriptive", [outcome], group=group),
             call("fake-stats-normal", "shapiro_wilk", [outcome], group=group),
             call("fake-stats-levene", "levene", [outcome, group]),
             call("fake-stats-welch", "welch_t_test", [outcome, group]),
             call("fake-stats-anova", "one_way_anova", [outcome, group])]
    if "data_visualization" in names:
        calls.append({"call_id": "fake-chart", "name": "data_visualization", "arguments": {
            "data_file_id": file_id, "spec": {
                "title": f"Mean {outcome} by {group}", "mark": "bar",
                "encoding": {"x": {"field": group, "type": "nominal"},
                             "y": {"field": outcome, "type": "quantitative", "aggregate": "mean"}}}}})
    return calls


def stats_enrich(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    quoted = [c for c in out.get("claims", []) if c.get("evidence")]   # document passages, when there are any
    results = {cid: env for cid, env in _results(messages).items() if env.get("outcome") == "OK"}
    outcome, group = _roles(messages)
    computed = [{"function": env["data"]["function"], "parameters": {}, "result": env["data"]["result"],
                 "tool_call_id": cid, "warnings": env["data"].get("warnings", [])}
                for cid, env in results.items() if "function" in (env.get("data") or {})]
    out["computed_results"] = computed
    out["chart_spec"] = (results.get("fake-chart") or {}).get("data", {}).get("spec")
    out["multiple_comparisons_note"] = None
    test_id = "fake-stats-welch" if "fake-stats-welch" in results else "fake-stats-anova"
    test = (results.get(test_id) or {}).get("data", {}).get("result")
    assumptions = []
    if "fake-stats-normal" in results:
        worst = min(t["p_value"] for t in results["fake-stats-normal"]["data"]["result"]["tests"])
        assumptions.append({"assumption": f"{outcome} is roughly normal in each group",
                            "status": "MET" if worst >= 0.05 else "VIOLATED",
                            "evidence": "fake-stats-normal"})
    assumptions.append({"assumption": "Observations are independent", "status": "UNCHECKED", "evidence": None})
    name = "Welch's t-test" if test_id == "fake-stats-welch" else "One-way ANOVA"
    out["test_recommendation"] = {
        "test": name if test else "Welch's t-test",
        "rationale": f"Compares the mean {outcome or 'outcome'} between the groups of {group or 'the design'} "
                     "without assuming equal variances.",
        "assumptions": assumptions, "alternatives": ["Mann-Whitney U test", "Kruskal-Wallis test"]}
    if test:
        out["interpretation"] = (f"The {name} gives a test statistic of {test['statistic']} with p = "
                                 f"{test['p_value']}. Read this as a difference between groups in this data.")
        out["claims"] = quoted + [{"statement": f"In this data, {name} on {outcome} by {group} gives p = {test['p_value']}.",
                          "finding_type": "INTERPRETATION", "evidence": []}]
    elif "fake-stats-n" in results:
        n = results["fake-stats-n"]["data"]["result"]["n_per_group"]
        out["interpretation"] = f"Detecting a medium effect (0.5) with power 0.8 needs {n} participants per group."
        out["claims"] = quoted + [{"statement": f"A two-group study needs {n} per group for this effect size.",
                          "finding_type": "INTERPRETATION", "evidence": []}]
    else:
        out["interpretation"] = "No test result is available; the recommendation is untested."
        out["claims"] = quoted
    out["summary"] = f"Fake statistical analysis: {name if test else 'test recommendation'}. {FAKE_NOTICE}"
    return out


TOOL_PLANS["DatasetDiscoveryOutput"] = dataset_plan
ENRICHERS["DatasetDiscoveryOutput"] = dataset_enrich
TOOL_PLANS["StatisticalAnalysisOutput"] = stats_plan
ENRICHERS["StatisticalAnalysisOutput"] = stats_enrich
