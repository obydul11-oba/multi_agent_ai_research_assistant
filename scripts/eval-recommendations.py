#!/usr/bin/env python3
# Recommendation evaluation (blueprint Ch.10.8, Ch.29.2 question 1; PROGRESS A39): sends every labelled request of
# evals/recommendation/requests.yaml to a running Core and scores the cards against the labels.
#   cd backend/agent-runtime && uv run python ../../scripts/eval-recommendations.py [base-url] [--json report.json]
# Needs the API and the runtime API (the analyzer; LLM_PROVIDER=fake measures the fake analyzer, which equals the
# rules, so the Ch.29 targets mean something only with a real model). Exit 1 when a target is missed.
"""Metrics (Ch.29.2): top-1 accuracy (the first card is one of the request's acceptable agents), recall@3 (the best
label is among the first three cards), false-recommendation rate on out-of-scope requests (any card at all, or no
422 OUT_OF_SCOPE when the analyzer is the model). Vague requests are reported, not scored."""
import json
import sys
import uuid
from pathlib import Path

import urllib.error
import urllib.request

import yaml

ROOT = Path(__file__).resolve().parents[1]
ARGS = [a for i, a in enumerate(sys.argv[1:], 1) if not a.startswith("--") and sys.argv[i - 1] != "--json"]
BASE = ARGS[0] if ARGS else "http://localhost:8080"
REPORT = sys.argv[sys.argv.index("--json") + 1] if "--json" in sys.argv else None
TARGETS = {"top1": 0.85, "recall3": 0.95, "false_rate": 0.05}
PER_USER = 25   # below the per-user hourly recommendation limit (30)


class Client:
    def __init__(self):
        self.cookie = self.csrf = None

    def call(self, method, path, body=None):
        h = {"Content-Type": "application/json"}
        if self.csrf:
            h["X-CSRF-Token"] = self.csrf
        if self.cookie:
            h["Cookie"] = self.cookie
        req = urllib.request.Request(BASE + path, None if body is None else json.dumps(body).encode(), h,
                                     method=method)
        try:
            with urllib.request.urlopen(req) as r:
                status, b, sc = r.status, r.read(), r.headers.get("Set-Cookie")
        except urllib.error.HTTPError as e:
            status, b, sc = e.code, e.read(), e.headers.get("Set-Cookie")
        if sc and sc.startswith("rw_session="):
            self.cookie = sc.split(";", 1)[0]
        return status, (json.loads(b) if b else None)


def new_session():
    c = Client()
    email = f"eval-{uuid.uuid4()}@example.org"
    s, b = c.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                     "displayName": "eval"})
    assert s == 201, (s, b)
    s, b = c.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
    assert s == 200, (s, b)
    c.csrf = b["csrfToken"]
    s, p = c.call("POST", "/api/v1/projects", {"name": "Recommendation evaluation", "researchTopic": "research"})
    assert s == 201, (s, p)
    return c, p["id"]


def main() -> int:
    cases = yaml.safe_load((ROOT / "evals" / "recommendation" / "requests.yaml").read_text())["requests"]
    rows, client, pid = [], None, None
    for i, case in enumerate(cases):
        if i % PER_USER == 0:
            client, pid = new_session()
        s, b = client.call("POST", f"/api/v1/projects/{pid}/recommendations", {"requestText": case["text"]})
        cards = [c["agentId"] for c in (b or {}).get("recommendations", [])] if s == 201 else []
        rows.append({"text": case["text"], "labels": case["agents"], "out_of_scope": bool(case.get("out_of_scope")),
                     "status": s, "cards": cards, "mode": (b or {}).get("analyzerMode")})

    labelled = [r for r in rows if r["labels"]]
    oos = [r for r in rows if r["out_of_scope"]]
    vague = [r for r in rows if not r["labels"] and not r["out_of_scope"]]
    top1 = sum(1 for r in labelled if r["cards"][:1] and r["cards"][0] in r["labels"]) / max(1, len(labelled))
    recall3 = sum(1 for r in labelled if r["labels"][0] in r["cards"][:3]) / max(1, len(labelled))
    false_rate = sum(1 for r in oos if r["cards"]) / max(1, len(oos))
    modes = sorted({r["mode"] for r in rows if r["mode"]})
    result = {"requests": len(rows), "labelled": len(labelled), "out_of_scope": len(oos), "vague": len(vague),
              "analyzer_modes": modes, "top1": round(top1, 3), "recall3": round(recall3, 3),
              "false_rate": round(false_rate, 3),
              "vague_with_cards": sum(1 for r in vague if r["cards"]), "targets": TARGETS}
    for r in labelled:
        if not (r["cards"][:1] and r["cards"][0] in r["labels"]):
            print(f"MISS  top-1 {r['cards'][:3]!s:<55} want {r['labels']}: {r['text'][:70]}")
    for r in oos:
        if r["cards"]:
            print(f"FALSE {r['cards'][:3]!s:<55} out of scope: {r['text'][:70]}")
    print(json.dumps(result, indent=2))
    if REPORT:
        Path(REPORT).write_text(json.dumps({"summary": result, "rows": rows}, indent=2))
    met = top1 >= TARGETS["top1"] and recall3 >= TARGETS["recall3"] and false_rate <= TARGETS["false_rate"]
    print("TARGETS MET" if met else "TARGETS MISSED (Ch.29.2)")
    return 0 if met else 1


if __name__ == "__main__":
    sys.exit(main())
