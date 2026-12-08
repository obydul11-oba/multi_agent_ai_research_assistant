"""Scores a Literature Review run against a gold set (blueprint Ch.12.4 evaluation measures).

    python -m agent_runtime.evals.review gold.json run.json

``gold.json`` follows ``evals/agents/literature-review/gold-sample.json``: documents by title, and per dimension
either ``{"must_include": [terms]}`` or ``{"not_reported": true}``. ``run.json`` holds the run's ``output`` (the
payload), ``titles`` (document id -> title) and optionally ``evidenceChecks`` (the verdicts sent to the Core).

Measures:
- ``document_coverage``: gold documents that have a matrix row;
- ``cell_accuracy``: gold cells answered correctly (a missing row counts every cell wrong); correct means "not
  reported" for a not_reported cell, else a reported value containing every must_include term (case ignored);
- ``evidence_support_precision``: evidence items judged SUPPORTS among those judged at all (UNCHECKED left out);
- ``not_reported_rate``: share of the output's cells that say "not reported".
"""
import json
import sys
from pathlib import Path
from typing import Any

NOT_REPORTED = "not reported"


def _norm(text: str) -> str:
    return " ".join(str(text).split()).casefold()


def cell_correct(expected: dict[str, Any], value: str | None) -> bool:
    reported = value is not None and _norm(value).strip(" .") != NOT_REPORTED
    if expected.get("not_reported"):
        return not reported
    return reported and all(_norm(t) in _norm(value) for t in expected.get("must_include", []))


def score(gold: dict[str, Any], run: dict[str, Any]) -> dict[str, Any]:
    output, titles = run.get("output") or {}, run.get("titles") or {}
    rows = {_norm(titles.get(r.get("document_id"), r.get("document_id", ""))): r for r in output.get("matrix", [])}
    covered, correct, total, errors = 0, 0, 0, []
    for doc in gold.get("documents", []):
        row = rows.get(_norm(doc["title"]))
        covered += row is not None
        values = {_norm(c.get("dimension", "")): c.get("value") for c in (row or {}).get("cells", [])}
        for dim, expected in doc.get("cells", {}).items():
            total += 1
            value = values.get(_norm(dim))
            if row is not None and cell_correct(expected, value):
                correct += 1
            else:
                errors.append({"document": doc["title"], "dimension": dim, "expected": expected, "got": value})
    verdicts = [c.get("verdict") for c in run.get("evidenceChecks") or [] if c.get("verdict") != "UNCHECKED"]
    cells = [c for r in output.get("matrix", []) for c in r.get("cells", [])]
    blank = sum(1 for c in cells if _norm(c.get("value", "")).strip(" .") == NOT_REPORTED)
    documents = len(gold.get("documents", []))
    return {
        "documents": documents,
        "document_coverage": round(covered / documents, 3) if documents else None,
        "cells": total,
        "cell_accuracy": round(correct / total, 3) if total else None,
        "evidence_items": len(verdicts),
        "evidence_support_precision": round(verdicts.count("SUPPORTS") / len(verdicts), 3) if verdicts else None,
        "not_reported_rate": round(blank / len(cells), 3) if cells else None,
        "errors": errors,
    }


def main(argv: list[str] | None = None) -> None:
    args = argv if argv is not None else sys.argv[1:]
    if len(args) != 2:
        raise SystemExit("usage: python -m agent_runtime.evals.review gold.json run.json")
    gold, run = (json.loads(Path(a).read_text()) for a in args)
    print(json.dumps(score(gold, run), indent=2))


if __name__ == "__main__":
    main()
