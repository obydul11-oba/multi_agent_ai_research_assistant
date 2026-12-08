"""Scores two raters' rubric ratings (blueprint Ch.12.6 "rubric scores from two raters", Ch.12.7 "expert rubric").

    python -m agent_runtime.evals.rubric rubric.json ratings.json

``rubric.json`` follows ``evals/agents/question-hypothesis/rubric.json`` (criteria and a 1..5 scale);
``ratings.json`` follows ``ratings-sample.json`` next to it: per scored run, each of exactly two raters' score per
criterion. Per criterion it reports each rater's mean, the mean of both, exact agreement, agreement within one
point, and quadratic weighted kappa (agreement beyond chance; 1 is perfect, 0 is chance). Overall: the mean of all
scores. Ratings outside the scale, unknown criteria or a third rater are errors, not silently dropped.
"""
import json
import sys
from pathlib import Path
from typing import Any


def weighted_kappa(a: list[int], b: list[int], low: int, high: int) -> float | None:
    """Quadratic weighted Cohen's kappa for two raters on an ordinal scale; None when it is undefined."""
    k = high - low + 1
    n = len(a)
    if n == 0 or k < 2:
        return None
    observed = [[0.0] * k for _ in range(k)]
    for x, y in zip(a, b, strict=True):
        observed[x - low][y - low] += 1
    row = [sum(r) for r in observed]
    col = [sum(observed[i][j] for i in range(k)) for j in range(k)]
    weight = [[((i - j) ** 2) / ((k - 1) ** 2) for j in range(k)] for i in range(k)]
    num = sum(weight[i][j] * observed[i][j] for i in range(k) for j in range(k))
    den = sum(weight[i][j] * row[i] * col[j] / n for i in range(k) for j in range(k))
    return None if den == 0 else round(1 - num / den, 3)


def score(rubric: dict[str, Any], ratings: dict[str, Any]) -> dict[str, Any]:
    low, high = rubric["scale"]["min"], rubric["scale"]["max"]
    criteria = list(rubric["criteria"])
    pairs: dict[str, tuple[list[int], list[int]]] = {c: ([], []) for c in criteria}
    raters: list[str] | None = None
    for item in ratings.get("items", []):
        names = sorted(item["raters"])
        if len(names) != 2:
            raise ValueError(f"{item.get('id')}: exactly two raters are needed, got {names}")
        raters = raters or names
        for name in names:
            unknown = set(item["raters"][name]) - set(criteria)
            if unknown:
                raise ValueError(f"{item.get('id')}: unknown criteria {sorted(unknown)}")
        for c in criteria:
            first, second = (item["raters"][r].get(c) for r in names)
            for v in (first, second):
                if not isinstance(v, int) or not low <= v <= high:
                    raise ValueError(f"{item.get('id')}: {c} must be a whole number from {low} to {high}, got {v!r}")
            pairs[c][0].append(first)
            pairs[c][1].append(second)
    out: dict[str, Any] = {"agent": rubric.get("agent"), "items": len(ratings.get("items", [])), "raters": raters,
                           "criteria": {}}
    every: list[int] = []
    for c, (a, b) in pairs.items():
        n = len(a)
        every += a + b
        out["criteria"][c] = {
            "mean_by_rater": [round(sum(a) / n, 2), round(sum(b) / n, 2)] if n else None,
            "mean": round((sum(a) + sum(b)) / (2 * n), 2) if n else None,
            "exact_agreement": round(sum(x == y for x, y in zip(a, b, strict=True)) / n, 3) if n else None,
            "within_one": round(sum(abs(x - y) <= 1 for x, y in zip(a, b, strict=True)) / n, 3) if n else None,
            "weighted_kappa": weighted_kappa(a, b, low, high),
        }
    out["overall_mean"] = round(sum(every) / len(every), 2) if every else None
    return out


def main(argv: list[str] | None = None) -> None:
    args = argv if argv is not None else sys.argv[1:]
    if len(args) != 2:
        raise SystemExit("usage: python -m agent_runtime.evals.rubric rubric.json ratings.json")
    rubric, ratings = (json.loads(Path(a).read_text()) for a in args)
    print(json.dumps(score(rubric, ratings), indent=2))


if __name__ == "__main__":
    main()
