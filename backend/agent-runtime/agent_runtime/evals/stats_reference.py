"""Checks statistical_compute against reference values (blueprint Ch.12.9 evaluation).

    python -m agent_runtime.evals.stats_reference ../../evals/agents/statistical-analysis/scenarios.json

Each scenario names a function, its columns of one of the inline CSV files (or numbers in parameters) and the
expected values: top-level result keys (``expected``), regression coefficients by term (``coefficient``) or the
first variable of a descriptive result (``variable``), within ``tolerance``. Prints one line per scenario and exits
non-zero when any differs.
"""
import json
import sys
from pathlib import Path
from typing import Any

from agent_runtime.tools.stats import DataFile, compute


def _profile(text: str) -> list[dict]:
    header = text.splitlines()[0].split(",")
    rows = [line.split(",") for line in text.splitlines()[1:] if line]
    out = []
    for i, name in enumerate(header):
        values = [r[i] for r in rows]
        try:
            [float(v) for v in values]
            kind = "INTEGER" if all(v.lstrip("-").isdigit() for v in values) else "NUMBER"
        except ValueError:
            kind = "TEXT"
        out.append({"name": name, "type": kind, "missing": 0, "distinct": len(set(values))})
    return out


def _close(got: Any, want: Any, tol: float) -> bool:
    if isinstance(want, list):
        return isinstance(got, list) and len(got) == len(want) and all(_close(g, w, tol) for g, w in zip(got, want))
    return isinstance(got, (int, float)) and abs(got - want) <= tol


def run(spec: dict) -> list[tuple[str, bool, str]]:
    files = {k: DataFile(k, f"{k}.csv", text.count("\n") - 1, ",", _profile(text), text)
             for k, text in spec["files"].items()}
    out = []
    for s in spec["scenarios"]:
        result, _ = compute(s["function"], files.get(s.get("file", "")), s.get("columns", []), s.get("parameters", {}))
        tol = s.get("tolerance", 1e-6)
        checks = [(k, result.get(k), v) for k, v in s.get("expected", {}).items()]
        coefs = {c["term"]: c["estimate"] for c in result.get("coefficients", [])}
        checks += [(f"coef {k}", coefs.get(k), v) for k, v in s.get("coefficient", {}).items()]
        first = (result.get("variables") or [{}])[0]
        checks += [(f"var {k}", first.get(k), v) for k, v in s.get("variable", {}).items()]
        bad = [f"{k}: {g} != {w}" for k, g, w in checks if not _close(g, w, tol)]
        out.append((s["id"], not bad, "; ".join(bad)))
    return out


def main(argv: list[str]) -> int:
    results = run(json.loads(Path(argv[0]).read_text()))
    for sid, ok, why in results:
        print(f"{'PASS' if ok else 'FAIL'}  {sid}" + (f": {why}" if why else ""))
    failed = sum(1 for _, ok, _ in results if not ok)
    print(f"{len(results) - failed}/{len(results)} scenarios match their reference values")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
