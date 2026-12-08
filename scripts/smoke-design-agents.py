#!/usr/bin/env python3
# Live check for U18 (Question/Hypothesis and Methodology agents, Ch.12.6-12.7): API + runtime + agent worker,
# fake LLM, catalog activated (1.1.0 of both agents). Needs scripts/dev-up.sh, run-api.sh, run-runtime.sh,
# run-worker.sh and scripts/publish-catalog.sh --activate. Run with:
#   cd backend/agent-runtime && uv run python ../../scripts/smoke-design-agents.py [base-url]
"""Runs Question/Hypothesis on a topic alone (no documents): every hypothesis is a HYPOTHESIS finding, the compound
one is flagged, approving keeps the type and bulk approval refuses it; the handoff to methodology.design is mapped
to the Methodology agent with the missing discipline left for the person: accepting without it is refused, with it
the run completes with a different alternative. A second Methodology run about farmers gets the platform's ethics
flag."""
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


def wait(eid):
    for _ in range(180):
        s, view = user.call("GET", f"/api/v1/executions/{eid}")
        if view["status"] in ("COMPLETED", "FAILED", "CANCELLED"):
            return view
        time.sleep(1)
    return view


def execute(agent, input_, title):
    s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations", {"agentId": agent, "title": title})
    s, run = user.call("POST", f"/api/v1/projects/{pid}/executions",
                       {"agentId": agent, "conversationId": conv["id"], "input": input_},
                       {"Idempotency-Key": str(uuid.uuid4())})
    assert s == 202, (s, run)
    return run["executionId"], wait(run["executionId"])


user = Client()
email = f"design-{uuid.uuid4()}@example.org"
assert user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "design"})[0] == 201
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Design smoke", "researchTopic": "rice blast detection"})
pid = project["id"]

s, agents = user.call("GET", "/api/v1/agents")
versions = {a["agentId"]: a["version"] for a in agents["items"]}
check("both agents listed at 1.1.0", versions.get("question-hypothesis") == "1.1.0"
      and versions.get("methodology") == "1.1.0", str({k: versions.get(k) for k in ("question-hypothesis", "methodology")}))

# ---- Question and Hypothesis, topic only ------------------------------------------------------------------------
qid, view = execute("question-hypothesis", {"topic": "rice blast detection"}, "Questions")
check("question-hypothesis run COMPLETED without documents", view["status"] == "COMPLETED",
      f"{view['status']} {view.get('error')}")
out = (view.get("output") or {}).get("payload") or {}
hyps = out.get("hypotheses", [])
check("two hypotheses, the compound one flagged", len(hyps) == 2 and hyps[0]["flags"] == []
      and "COMPOUND" in hyps[1]["flags"], str([h["flags"] for h in hyps]))
s, found = user.call("GET", f"/api/v1/projects/{pid}/findings?executionId={qid}")
hfind = [f for f in found["items"] if f["statement"].startswith("Hypothesis: ")]
check("every hypothesis is a HYPOTHESIS finding", len(hfind) == 2 and {f["findingType"] for f in hfind} == {"HYPOTHESIS"},
      str([(f["findingType"], f["statement"][:40]) for f in found["items"]]))
check("no SUPPORTED finding restates a hypothesis", not any(
    f["findingType"] == "SUPPORTED" and hyps[0]["statement"] in f["statement"] for f in found["items"]))
f = hfind[0]
s, r = user.call("POST", f"/api/v1/projects/{pid}/findings/bulk-approve",
                 {"items": [{"findingId": f["findingId"], "version": f["version"]}]})
check("bulk approval refuses a hypothesis", s == 422 and r["code"] == "BULK_NOT_ALLOWED", f"{s} {r and r.get('code')}")
s, r = user.call("POST", f"/api/v1/projects/{pid}/findings/{f['findingId']}/approve", {"version": f["version"]})
s2, after = user.call("GET", f"/api/v1/projects/{pid}/findings/{f['findingId']}")
check("approving keeps it a HYPOTHESIS", s == 200 and after["reviewStatus"] == "APPROVED"
      and after["findingType"] == "HYPOTHESIS", f"{s} {after.get('reviewStatus')} {after.get('findingType')}")
md = psql(f"SELECT rendered_markdown FROM execution_outputs WHERE execution_id = '{qid}';")
check("stored Markdown has questions and hypotheses", "## Research questions" in md and "## Hypotheses" in md
      and "Platform checks: COMPOUND" in md)

# ---- the handoff to methodology.design ------------------------------------------------------------------------
s, hs = user.call("GET", f"/api/v1/projects/{pid}/handoffs?status=PROPOSED&sourceExecutionId={qid}")
h = hs["items"][0] if s == 200 and hs["items"] else {}
check("proposal mapped to the Methodology agent", h.get("suggestedAgentId") == "methodology"
      and h.get("neededCapability") == "methodology.design", json.dumps(h)[:200])
question = (h.get("proposedInput") or {}).get("research_question", "")
check("the question is carried, the discipline left to the person", bool(question)
      and "discipline" not in (h.get("proposedInput") or {}), str(h.get("proposedInput")))
s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations", {"agentId": "methodology", "title": "Design"})
s, r = user.call("POST", f"/api/v1/projects/{pid}/handoffs/{h['handoffId']}/accept",
                 {"conversationId": conv["id"]}, {"Idempotency-Key": str(uuid.uuid4())})
check("accepting without the discipline is refused", s == 400 and r["code"] == "VALIDATION_FAILED", f"{s} {r and r.get('code')}")
s, acc = user.call("POST", f"/api/v1/projects/{pid}/handoffs/{h['handoffId']}/accept",
                   {"conversationId": conv["id"], "input": {"research_question": question, "discipline": "plant pathology"}},
                   {"Idempotency-Key": str(uuid.uuid4())})
check("accepting with it starts Methodology", s == 202 and acc.get("executionId"), f"{s} {acc}")
mview = wait(acc["executionId"])
check("methodology run COMPLETED", mview["status"] == "COMPLETED", f"{mview['status']} {mview.get('error')}")
mout = (mview.get("output") or {}).get("payload") or {}
check("an alternative different from the recommendation", mout.get("alternatives") and
      mout["alternatives"][0]["design"] != mout["recommended_design"]["design"])
check("no ethics flag for an image study", mout.get("ethics_review_likely") is False, str(mout.get("ethics_notes")))

# ---- ethics flag from the platform -------------------------------------------------------------------------------
eid, eview = execute("methodology", {"research_question": "How do farmers decide when to spray against rice blast?",
                                     "discipline": "agricultural economics"}, "Farmers")
eout = (eview.get("output") or {}).get("payload") or {}
check("farmer study: ethics flag set by the platform", eview["status"] == "COMPLETED"
      and eout.get("ethics_review_likely") is True
      and any("people in the field" in n for n in eout.get("ethics_notes", [])), str(eout.get("ethics_notes")))
md = psql(f"SELECT rendered_markdown FROM execution_outputs WHERE execution_id = '{eid}';")
check("stored Markdown states the ethics flag", "**Ethics approval is likely to be needed.**" in md)

print(f"\n{'ALL PASSED' if not failures else f'{len(failures)} FAILED: {failures}'}")
sys.exit(1 if failures else 0)
