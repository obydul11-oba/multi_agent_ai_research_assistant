"""Unsupported-claim rate and citation accuracy of an Academic Writing output against a citation gold (blueprint
Ch.12.10 evaluation).

    python -m agent_runtime.evals.writing_citations gold.json output.json

``gold.json`` follows ``evals/agents/academic-writing/gold-sample.json``: the expected statements, each with the keys
that support it (empty: no project source does). ``output.json`` is a run's output payload (or any JSON with
``text``). Each output sentence is matched to the most similar gold statement (similarity at least 0.6, case,
spacing and citation marks ignored).

- citation accuracy: cited keys that the matched statement lists / cited keys in matched sentences;
- unsupported-claim rate: matched sentences whose statement no key supports that are not marked [needs source] /
  matched sentences whose statement no key supports (citing a key there does not help: no source supports it);
- wrongly cited: sentences whose keys are all wrong for their statement;
- new sentences: output sentences that match no statement (reported, not scored).
"""
import json
import re
import sys
from difflib import SequenceMatcher
from pathlib import Path

_KEY = re.compile(r"\[([SD]\d{1,3})\]")
_SENTENCE = re.compile(r"[^.!?]+(?:[.!?]+|$)")
NEEDS = "[needs source]"


def _bare(text: str) -> str:
    return " ".join(_KEY.sub("", text).replace(NEEDS, "").split()).casefold().rstrip(" .")


def score(gold: dict, output: dict) -> dict:
    statements = gold["statements"]
    cited = right = unsupported_total = unsupported_bad = 0
    new, wrong = [], []
    for m in _SENTENCE.finditer(output.get("text", "")):
        sentence = m.group(0).strip()
        if not sentence:
            continue
        bare = _bare(sentence)
        best = max(statements, key=lambda s: SequenceMatcher(None, bare, _bare(s["text"])).ratio())
        if SequenceMatcher(None, bare, _bare(best["text"])).ratio() < 0.6:
            new.append(sentence)
            continue
        keys = _KEY.findall(sentence)
        good = [k for k in keys if k in best["keys"]]
        cited += len(keys)
        right += len(good)
        if keys and not good:
            wrong.append(sentence)
        if not best["keys"]:
            unsupported_total += 1
            if NEEDS not in sentence:
                unsupported_bad += 1
    return {"citation_accuracy": round(right / cited, 4) if cited else None, "cited": cited,
            "wrongly_cited": wrong,
            "unsupported_claim_rate": round(unsupported_bad / unsupported_total, 4) if unsupported_total else None,
            "new_sentences": new}


def main(argv: list[str]) -> int:
    print(json.dumps(score(json.loads(Path(argv[0]).read_text()), json.loads(Path(argv[1]).read_text())), indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
