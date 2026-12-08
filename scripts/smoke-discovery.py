#!/usr/bin/env python3
# Live check for U12 (Research Discovery, Ch.12.3, Ch.16.2-16.3, Ch.24.4-24.5): API + runtime + agent worker +
# Postgres + Redis, fake LLM and fake scholarly provider (SCHOLARLY_PROVIDER=fake; no key, no network).
# Needs scripts/dev-up.sh, run-api.sh, run-runtime.sh, run-worker.sh and an activated catalog
# (scripts/publish-catalog.sh --activate):
#   python3 scripts/smoke-discovery.py [base-url]
"""Runs Research Discovery twice and checks candidates, the search log, the preprint merge, CANDIDATE sources with
the platform's verification, inclusion by the user, and that a repeated search adds no duplicates."""
import json, subprocess, sys, time, urllib.error, urllib.request, uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080"
ENV = dict(line.split("=", 1) for line in (ROOT / ".env").read_text().splitlines()
           if line and not line.startswith("#") and "=" in line)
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

    def call(self, method, path, body=None, headers=None):
        h = {"Content-Type": "application/json"}
        if self.csrf:
            h["X-CSRF-Token"] = self.csrf
        if self.cookie:
            h["Cookie"] = self.cookie
        h.update(headers or {})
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


user = Client()
email = f"discovery-{uuid.uuid4()}@example.org"
assert user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "discovery"})[0] == 201
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Discovery smoke",
                                                    "researchTopic": "rice blast detection with deep learning"})
pid = project["id"]
s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations",
                    {"agentId": "research-discovery", "title": "Find papers"})
started = time.time()


def discover():
    s, run = user.call("POST", f"/api/v1/projects/{pid}/executions",
                       {"agentId": "research-discovery", "conversationId": conv["id"],
                        "input": {"topic": "rice blast detection with deep learning", "from_year": 2018,
                                  "max_results": 5}},
                       {"Idempotency-Key": str(uuid.uuid4())})
    assert s == 202, (s, run)
    for _ in range(120):
        s, view = user.call("GET", f"/api/v1/executions/{run['executionId']}")
        if view["status"] in ("COMPLETED", "FAILED", "CANCELLED"):
            return run["executionId"], view
        time.sleep(1)
    return run["executionId"], view


eid, view = discover()
check("discovery run COMPLETED", view["status"] == "COMPLETED", view["status"])
payload = ((view.get("output") or {}).get("payload")) or {}
cands, log = payload.get("candidates", []), payload.get("search_log", [])
check("5 candidates, all from 2018 on", len(cands) == 5 and all((c.get("year") or 0) >= 2018 for c in cands),
      f"{len(cands)} candidate(s), years {[c.get('year') for c in cands]}")
check("search log: academic_search query, providers and date", bool(log) and all(
    e.get("query") and e.get("provider") and e.get("searched_at") for e in log), json.dumps(log)[:160])
check("preprint merged into its published version", not any("10.48550/" in (c.get("doi") or "") for c in cands)
      and payload.get("excluded_count", 0) >= 1, f"excluded={payload.get('excluded_count')} "
      f"reasons={payload.get('exclusion_reasons')}")
tools = psql(f"SELECT string_agg(DISTINCT tool_id || ':' || outcome, ',') FROM tool_execution_logs "
             f"WHERE execution_id = '{eid}';")
check("academic_search went through the tool gateway", "academic_search:OK" in tools, tools)

s, srcs = user.call("GET", f"/api/v1/projects/{pid}/sources?inclusion=CANDIDATE")
items = srcs["items"]
check("candidates saved as CANDIDATE sources", len(items) == 5 and all(i["origin"] == "DISCOVERY" for i in items),
      f"{len(items)} source(s)")
check("each source verified by the platform", all(i["verificationStatus"] == "VERIFIED" for i in items),
      ", ".join(i["verificationStatus"] for i in items))
check("relevance reason and access status kept", all(i["relevanceReason"] and i["accessStatus"] in
                                                     ("OPEN", "CLOSED", "UNKNOWN") for i in items))
event = psql(f"SELECT payload->>'sourceCount' FROM execution_events WHERE execution_id = '{eid}' "
             f"AND payload->>'status' = 'COMPLETED';")
check("completion event counts the sources", event == "5", event)

s, r = user.call("PATCH", f"/api/v1/projects/{pid}/sources/{items[0]['sourceId']}", {"inclusion": "INCLUDED"})
check("user includes a candidate", s == 200 and r["inclusion"] == "INCLUDED", f"{s}")

# The same search again adds nothing: every DOI is already in the project (Ch.24.5).
eid2, view2 = discover()
check("second run COMPLETED", view2["status"] == "COMPLETED", view2["status"])
s, all_src = user.call("GET", f"/api/v1/projects/{pid}/sources")
check("no duplicate sources on a repeated search", len(all_src["items"]) == 5, f"{len(all_src['items'])}")

print(f"\n{time.time() - started:.0f} s")
print("all checks passed" if not failures else f"{len(failures)} failed: {failures}")
sys.exit(1 if failures else 0)
