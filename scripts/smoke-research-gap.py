#!/usr/bin/env python3
# Live check for U14 (Research Gap, Ch.12.5, Ch.14.3, Workflows D and E): API + runtime + agent worker + ingestion
# worker + Postgres + Redis + SeaweedFS, fake LLM, embeddings and scholarly sources. Needs scripts/dev-up.sh,
# run-api.sh, run-runtime.sh, run-worker.sh, run-ingestion-worker.sh and an activated catalog. Run with:
#   cd backend/agent-runtime && uv run python ../../scripts/smoke-research-gap.py [base-url]
"""Ingests two papers that state limitations, runs Literature Review and approves its findings (Workflow D), runs
Research Gap, checks labels, bounded coverage, counter-evidence search, gap findings and the export, then follows the
gap run's handoff (Workflow E): mapped to Research Discovery with the invalid field dropped, accepted through the
normal start path, discovery completes with CANDIDATE sources; replay, closed and declined proposals."""
import hashlib, json, subprocess, sys, textwrap, time, urllib.error, urllib.request, uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend" / "agent-runtime" / "tests"))
from pdfgen import build_pdf  # noqa: E402

FILLER = ("Observers recorded every plot at the same hour, and two reviewers checked each label before it was "
          "accepted into the study records. ") * 5
PAPERS = [
    {"title": "Greenhouse Detection of Rice Blast with Leaf Images",
     "sections": {"Methods": "A convolutional network classified leaf images taken in a greenhouse.",
                  "Results": "Accuracy reached 91 percent on the held-out greenhouse images.",
                  "Limitations": "A limitation of this study is that the detector was only tested on greenhouse "
                                 "images, never under field conditions."}},
    {"title": "Field Trials of Drone-based Blast Scouting",
     "sections": {"Methods": "Drones flew over irrigated plots in two districts during one season.",
                  "Results": "Accuracy dropped to 70 percent on field images with mixed lighting.",
                  "Future work": "Future work should cover several seasons and other rice varieties."}}]
QUESTION = "Where is rice blast detection still weak?"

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


def paper(doc: dict) -> bytes:
    lines = [(18, doc["title"])]
    for heading, text in doc["sections"].items():
        lines.append((13, heading))
        lines += [(10, ln) for ln in textwrap.wrap(text + " " + FILLER, 95)]
    pages = [lines[i:i + 40] for i in range(0, len(lines), 40)]
    return build_pdf(pages, {"Title": doc["title"], "Author": "Smoke Test"})


def execute(agent, input_, title):
    s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations", {"agentId": agent, "title": title})
    s, run = user.call("POST", f"/api/v1/projects/{pid}/executions",
                       {"agentId": agent, "conversationId": conv["id"], "input": input_},
                       {"Idempotency-Key": str(uuid.uuid4())})
    assert s == 202, (s, run)
    return run["executionId"], wait(run["executionId"])


def wait(eid):
    for _ in range(180):
        s, view = user.call("GET", f"/api/v1/executions/{eid}")
        if view["status"] in ("COMPLETED", "FAILED", "CANCELLED"):
            return view
        time.sleep(1)
    return view


user = Client()
email = f"gap-{uuid.uuid4()}@example.org"
assert user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "gap"})[0] == 201
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Gap smoke", "researchTopic": "rice blast detection"})
pid = project["id"]
started = time.time()

docs = []
for d in PAPERS:
    data = paper(d)
    s, reg = user.call("POST", f"/api/v1/projects/{pid}/documents",
                       {"filename": d["title"] + ".pdf", "sizeBytes": len(data), "mimeType": "application/pdf",
                        "sha256": hashlib.sha256(data).hexdigest()})
    req = urllib.request.Request(reg["upload"]["url"], data, {"Content-Type": "application/pdf"}, method="PUT")
    urllib.request.urlopen(req).read()
    user.call("POST", f"/api/v1/projects/{pid}/documents/{reg['documentId']}/complete")
    docs.append(reg["documentId"])
for doc in docs:
    for _ in range(300):
        s, st = user.call("GET", f"/api/v1/projects/{pid}/documents/{doc}/status")
        if st["status"] in ("READY", "PARTIAL", "FAILED") and st.get("jobStatus") in ("SUCCEEDED", "FAILED"):
            break
        time.sleep(1)
    check(f"paper {doc[:8]} ingested", st["status"] == "READY", st["status"])

# ---- Workflow D: review, approve, then look for gaps ----------------------------------------------------------
rid, view = execute("literature-review", {"question": QUESTION, "document_ids": docs}, "Review")
check("review run COMPLETED", view["status"] == "COMPLETED", f"{view['status']} {view.get('error')}")
s, found = user.call("GET", f"/api/v1/projects/{pid}/findings?executionId={rid}")
approved = []
for f in [f for f in found["items"] if f["findingType"] == "SUPPORTED"][:3]:
    s, r = user.call("POST", f"/api/v1/projects/{pid}/findings/{f['findingId']}/approve", {"version": f["version"]})
    if s == 200:
        approved.append(f["findingId"])
check("review findings approved", bool(approved), f"{len(approved)} approved")

gid, view = execute("research-gap", {"focus_question": QUESTION}, "Gaps")
check("gap run COMPLETED", view["status"] == "COMPLETED", f"{view['status']} {view.get('error')}")
out = (view.get("output") or {}).get("payload") or {}
gaps = out.get("gaps", [])
backed = [g for g in gaps if g["label"] == "EVIDENCE_BACKED"]
check("an EVIDENCE_BACKED gap with a located quote", bool(backed) and all(g["supporting"] for g in backed),
      f"{[(g['title'], g['label']) for g in gaps]}")
check("a SPECULATIVE gap without quotes", any(g["label"] == "SPECULATIVE" and not g["supporting"] for g in gaps))
check("sources examined counts both papers", out.get("sources_examined") == 2, str(out.get("sources_examined")))
check("coverage is bounded by the platform", all(g["coverage"].startswith(
    "Not found among the 2 sources examined. No external search was run.") for g in gaps),
      gaps[0]["coverage"] if gaps else "")
check("no external search was run", out.get("external_search_run") is False)
manifest = json.loads(psql(f"SELECT context_manifest FROM agent_executions WHERE id = '{gid}';"))
check("approved findings were in the context", set(approved) <= set(manifest.get("findingIds") or []),
      str(manifest.get("findingIds")))
notes = json.loads(psql(f"SELECT validation_report FROM execution_outputs WHERE execution_id = '{gid}';"))["notes"]
judges = psql(f"SELECT count(*) FROM llm_usage WHERE execution_id = '{gid}' AND purpose = 'verification';")
check("counter-evidence judged, then the evidence check", judges == "2"
      and not any("counter-evidence search skipped" in n for n in notes), f"{judges} judge call(s), notes {notes}")
s, gf = user.call("GET", f"/api/v1/projects/{pid}/findings?executionId={gid}")
gap_findings = [f for f in gf["items"] if f["statement"].startswith("Research gap: ")]
check("every gap became a reviewable finding", len(gap_findings) == len(gaps),
      str(sorted(f["findingType"] for f in gap_findings)))
md = psql(f"SELECT rendered_markdown FROM execution_outputs WHERE execution_id = '{gid}';")
check("export Markdown has the gaps", "## Research gaps" in md and "Not found among the 2 sources" in md)

# ---- Workflow E: the handoff -------------------------------------------------------------------------------------
proposed = psql(f"SELECT count(*) FROM execution_events WHERE execution_id = '{gid}' "
                "AND event_type = 'handoff.proposed';")
check("handoff.proposed event", proposed == "1", proposed)
s, hs = user.call("GET", f"/api/v1/projects/{pid}/handoffs?status=PROPOSED&sourceExecutionId={gid}")
h = hs["items"][0] if s == 200 and hs["items"] else {}
check("proposal mapped to Research Discovery", h.get("suggestedAgentId") == "research-discovery"
      and h.get("neededCapability") == "paper.search" and h.get("reasonIsAgentGenerated") is True, json.dumps(h)[:200])
check("invalid field dropped, valid ones kept", h.get("proposedInput") == {"query": QUESTION, "from_year": 2021},
      str(h.get("proposedInput")))
s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations",
                    {"agentId": "research-discovery", "title": "Follow-up search"})
key = str(uuid.uuid4())
s, acc = user.call("POST", f"/api/v1/projects/{pid}/handoffs/{h['handoffId']}/accept",
                   {"conversationId": conv["id"]}, {"Idempotency-Key": key})
check("accept -> 202 with a new execution", s == 202 and acc.get("executionId"), f"{s} {acc}")
s, again = user.call("POST", f"/api/v1/projects/{pid}/handoffs/{h['handoffId']}/accept",
                     {"conversationId": conv["id"]}, {"Idempotency-Key": key})
check("same key -> same execution", s == 202 and again.get("executionId") == acc.get("executionId"), f"{s}")
s, r = user.call("POST", f"/api/v1/projects/{pid}/handoffs/{h['handoffId']}/decline")
check("decided proposal -> 409 HANDOFF_CLOSED", s == 409 and r["code"] == "HANDOFF_CLOSED", f"{s}")
dview = wait(acc["executionId"])
check("discovery run COMPLETED", dview["status"] == "COMPLETED", f"{dview['status']} {dview.get('error')}")
din = psql(f"SELECT input FROM agent_executions WHERE id = '{acc['executionId']}';")
check("discovery got the handoff input", json.loads(din) == {"query": QUESTION, "from_year": 2021}, din)
cands = psql(f"SELECT count(*) FROM project_sources WHERE project_id = '{pid}' AND inclusion = 'CANDIDATE' "
             f"AND discovered_by_execution_id = '{acc['executionId']}';")
check("discovery candidates stored as CANDIDATE sources", int(cands) > 0, cands)
status = psql(f"SELECT status || '|' || target_execution_id FROM handoff_requests WHERE id = '{h['handoffId']}';")
check("handoff ACCEPTED with its target", status == f"ACCEPTED|{acc['executionId']}", status)

# A second gap run without approved findings; its proposal is declined.
g2, view2 = execute("research-gap", {"focus_question": QUESTION, "use_approved_findings": False}, "Gaps again")
out2 = (view2.get("output") or {}).get("payload") or {}
check("second gap run states that findings were not used",
      "Approved findings were not used, as requested." in out2.get("limitations", []), str(out2.get("limitations")))
s, hs2 = user.call("GET", f"/api/v1/projects/{pid}/handoffs?sourceExecutionId={g2}")
s, r = user.call("POST", f"/api/v1/projects/{pid}/handoffs/{hs2['items'][0]['handoffId']}/decline")
check("decline -> 204", s == 204, f"{s}")
s, hs3 = user.call("GET", f"/api/v1/projects/{pid}/handoffs?status=PROPOSED")
check("no proposal left open", s == 200 and hs3["items"] == [], str(len(hs3.get("items", []))))

print(f"\n{time.time() - started:.0f} s")
print("all checks passed" if not failures else f"{len(failures)} failed: {failures}")
sys.exit(1 if failures else 0)
