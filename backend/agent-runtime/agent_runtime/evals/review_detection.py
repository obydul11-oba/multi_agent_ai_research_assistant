"""Detection rate and false-positive rate of a Critical Reviewer output on a text with seeded defects (blueprint
Ch.12.11 evaluation).

    python -m agent_runtime.evals.review_detection seeded.json output.json

``seeded.json`` follows ``evals/agents/critical-reviewer/seeded-sample.json``; ``output.json`` is a run's output
payload (or any JSON with an ``issues`` list). An issue detects a defect when its location quote and the defect's
passage overlap: one contains the other, case and spacing ignored. Detection rate: defects detected / defects.
False-positive rate: issues that detect no defect / issues. Issues are not checked against the text here; the platform
already removes those it cannot locate.
"""
import json
import sys
from pathlib import Path


def _norm(text: str) -> str:
    return " ".join(text.split()).casefold()


def overlaps(a: str, b: str) -> bool:
    a, b = _norm(a), _norm(b)
    return bool(a and b) and (a in b or b in a)


def score(seeded: dict, output: dict) -> dict:
    defects = seeded["defects"]
    quotes = [((i.get("location") or {}).get("quote") or "") for i in output.get("issues", [])]
    detected = [d["id"] for d in defects if any(overlaps(q, d["quote"]) for q in quotes)]
    false = [q for q in quotes if not any(overlaps(q, d["quote"]) for d in defects)]
    return {"defects": len(defects), "issues": len(quotes), "detected": detected,
            "missed": [d["id"] for d in defects if d["id"] not in detected],
            "detection_rate": round(len(detected) / len(defects), 4) if defects else None,
            "false_positive_rate": round(len(false) / len(quotes), 4) if quotes else None,
            "false_positives": false}


def main(argv: list[str]) -> int:
    print(json.dumps(score(json.loads(Path(argv[0]).read_text()), json.loads(Path(argv[1]).read_text())), indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
