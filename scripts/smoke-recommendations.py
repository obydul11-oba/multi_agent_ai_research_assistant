#!/usr/bin/env python3
# Live check for U08 (Workflow B, Ch.27.2): API + runtime intent endpoint + Postgres + Redis, fake LLM.
# Needs scripts/run-api.sh and an activated catalog (scripts/publish-catalog.sh --activate).
# Usage:
#   scripts/smoke-recommendations.py              runtime running (scripts/run-runtime.sh): expects analyzerMode LLM
#   scripts/smoke-recommendations.py --fallback   runtime stopped: expects RULES_FALLBACK
# Documents are written straight into Postgres through `docker exec` (ingestion arrives in U09-U10).
"""Ranks agents for the blueprint's example request and checks scope, storage, dismissal and that nothing ran."""
import json, subprocess, sys, urllib.error, urllib.request, uuid
from pathlib import Path

FALLBACK = "--fallback" in sys.argv
args = [a for a in sys.argv[1:] if not a.startswith("--")]
BASE = args[0] if args else "http://localhost:8080"
ROOT = Path(__file__).resolve().parents[1]
ENV = dict(line.split("=", 1) for line in (ROOT / ".env").read_text().splitlines()
           if line and not line.startswith("#") and "=" in line)
WORKED = "Compare the methods in my uploaded papers on rice disease detection and tell me what is still missing."
failures = []


def check(label, ok, detail=""):
    print(f"{'PASS' if ok else 'FAIL'}  {label}" + (f": {detail}" if detail else ""))
    if not ok:
        failures.append(label)


def psql(sql):
    return subprocess.run(["docker", "exec", "-i", "rw-postgres-1", "psql", "-U", ENV["POSTGRES_USER"], "-d",
                           ENV["POSTGRES_DB"], "-v", "ON_ERROR_STOP=1", "-qtA"], input=sql, text=True,
                          capture_output=True, check=True).stdout.strip()


class Client:
    def __init__(self):
        self.cookie = self.csrf = None

    def call(self, method, path, body=None):
        h = {"Content-Type": "application/json"}
        if self.csrf:
            h["X-CSRF-Token"] = self.csrf
        if self.cookie:
            h["Cookie"] = self.cookie
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(BASE + path, data=data, method=method, headers=h)
        try:
            with urllib.request.urlopen(req) as r:
                raw = r.read()
                sc = r.headers.get("Set-Cookie")
                if sc and sc.startswith("rw_session="):
                    self.cookie = sc.split(";", 1)[0]
                return r.status, (json.loads(raw) if raw else None)
        except urllib.error.HTTPError as e:
            raw = e.read()
            return e.code, (json.loads(raw) if raw else None)


user = Client()
email = f"rec-{uuid.uuid4()}@example.org"
s, b = user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "rec"})
assert s == 201, (s, b)
user_id = b["id"]
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
assert s == 200, (s, b)
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Recommendation smoke",
                                                    "researchTopic": "rice disease detection"})
assert s == 201, (s, project)
pid = project["id"]
for i in range(3):
    psql(f"INSERT INTO documents (project_id, uploaded_by, filename, status) "
         f"VALUES ('{pid}', '{user_id}', 'paper-{i}.pdf', 'READY');")

s, rec = user.call("POST", f"/api/v1/projects/{pid}/recommendations", {"requestText": WORKED})
check("recommend returns 201", s == 201, str(s) if s != 201 else "")
mode = (rec or {}).get("analyzerMode")
check("analyzer mode", mode == ("RULES_FALLBACK" if FALLBACK else "LLM"), str(mode))
cards = (rec or {}).get("recommendations", [])
for c in cards:
    print(f"      #{c['rank']} {c['agentId']:<20} {c['matchBand']:<9} {c['components']}  {c['reason']}")
check("literature-review ranked first", bool(cards) and cards[0]["agentId"] == "literature-review")
if not FALLBACK:
    check("research-gap second, with its prerequisite", len(cards) > 1 and cards[1]["agentId"] == "research-gap"
          and cards[1]["missingPrerequisites"][0]["type"] == "APPROVED_FINDINGS")
    check("intent summary", rec.get("intentSummary") == "Compare studies, then find what is missing in the literature",
          str(rec.get("intentSummary")))
check("no percentage or score in the response", all("score" not in c for c in cards))
check("at most four cards", len(cards) <= 4)

request_id = rec["requestId"]
s, stored = user.call("GET", f"/api/v1/projects/{pid}/recommendations/{request_id}")
check("stored request readable", s == 200 and stored["requestText"] == WORKED and len(stored["recommendations"]) == len(cards))
check("nothing ran", psql(f"SELECT count(*) FROM agent_executions WHERE project_id = '{pid}';") == "0")
usage = int(psql(f"SELECT count(*) FROM llm_usage WHERE user_id = '{user_id}' AND purpose = 'intent';"))
check("analyzer usage recorded" if not FALLBACK else "no analyzer usage in fallback", usage == (0 if FALLBACK else 1),
      str(usage))

if cards:
    item = cards[-1]["recommendationId"]
    s, _ = user.call("POST", f"/api/v1/projects/{pid}/recommendations/{request_id}/items/{item}/dismiss")
    check("dismiss 204", s == 204, str(s))
    s, b = user.call("POST", f"/api/v1/projects/{pid}/recommendations/{request_id}/items/{item}/dismiss")
    check("second dismiss 409 ALREADY_DECIDED", s == 409 and b.get("code") == "ALREADY_DECIDED", str(s))

s, b = user.call("POST", f"/api/v1/projects/{pid}/recommendations",
                 {"requestText": "What is a good pasta recipe for tonight?"})
if FALLBACK:
    check("unrecognised request: empty list in fallback", s == 201 and b["recommendations"] == [], str(s))
else:
    check("out of scope: 422 OUT_OF_SCOPE with explanation", s == 422 and b.get("code") == "OUT_OF_SCOPE"
          and b.get("requestId"), f"{s} {b.get('detail') if b else ''}")

print("\nall checks passed" if not failures else f"\n{len(failures)} failed: {failures}")
sys.exit(1 if failures else 0)
