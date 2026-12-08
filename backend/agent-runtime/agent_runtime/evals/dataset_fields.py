"""Field accuracy of a Dataset Discovery output against what the repository records state (blueprint Ch.12.8).

    python -m agent_runtime.evals.dataset_fields gold.json output.json

``gold.json`` follows ``evals/agents/dataset-discovery/gold-sample.json``; ``output.json`` is a run's output
payload (or any JSON with a ``datasets`` list). Per field (licence, access_conditions, size, modality) it reports
accuracy over the datasets found in the gold set, where a field the record does not state must read UNKNOWN. A
licence given where the record states none is counted separately as *inferred*: the governing rule forbids it.
Datasets that are not in the gold set are reported as unmatched (the platform removes them in real runs).
"""
import json
import sys
from pathlib import Path

FIELDS = ("licence", "access_conditions", "size", "modality")
UNKNOWN = "UNKNOWN"


def _key(d: dict) -> tuple[str, str]:
    return d["repository"].strip().lower(), d["identifier"].strip().lower()


def score(gold: dict, output: dict) -> dict:
    records = {_key(r): r for r in gold["records"]}
    matched = [(d, records[_key(d)]) for d in output.get("datasets", []) if _key(d) in records]
    unmatched = [d["identifier"] for d in output.get("datasets", []) if _key(d) not in records]
    fields = {}
    for f in FIELDS:
        right = sum(1 for d, r in matched if (d.get(f) or UNKNOWN) == (r.get(f) or UNKNOWN))
        fields[f] = {"correct": right, "total": len(matched),
                     "accuracy": round(right / len(matched), 4) if matched else None}
    inferred = [d["identifier"] for d, r in matched if r.get("licence") is None and (d.get("licence") or UNKNOWN) != UNKNOWN]
    return {"matched": len(matched), "unmatched": unmatched, "fields": fields, "inferred_licences": inferred}


def main(argv: list[str]) -> int:
    result = score(json.loads(Path(argv[0]).read_text()), json.loads(Path(argv[1]).read_text()))
    print(json.dumps(result, indent=2))
    return 1 if result["inferred_licences"] else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
