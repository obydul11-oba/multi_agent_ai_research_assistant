#!/usr/bin/env python3
# Live check for U11 (Knowledge Hub, Ch.15, Ch.20.11, Ch.24, Ch.8.2): API + runtime + agent worker + ingestion worker
# + Postgres + Redis + SeaweedFS, fake LLM and fake embeddings.
# Needs scripts/dev-up.sh, run-api.sh, run-runtime.sh, run-worker.sh, run-ingestion-worker.sh and an activated
# catalog (scripts/publish-catalog.sh --activate). Run with the runtime's environment (test PDF generator):
#   cd backend/agent-runtime && uv run python ../../scripts/smoke-knowledge.py [base-url]
"""Uploads a paper, runs Literature Review twice, and checks findings, evidence, review, sources, search, the
context given to the second run and the rolling conversation summary."""
import hashlib, json, subprocess, sys, time, urllib.error, urllib.request, uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend" / "agent-runtime" / "tests"))
from pdfgen import sample_paper  # noqa: E402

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
email = f"knowledge-{uuid.uuid4()}@example.org"
assert user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "knowledge"})[0] == 201
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Knowledge smoke", "researchTopic": "rice blast"})
pid = project["id"]
started = time.time()

# A real paper through ingestion.
paper = sample_paper(body_pages=3)
s, reg = user.call("POST", f"/api/v1/projects/{pid}/documents",
                   {"filename": "Rice blast resistance.pdf", "sizeBytes": len(paper), "mimeType": "application/pdf",
                    "sha256": hashlib.sha256(paper).hexdigest()})
doc = reg["documentId"]
req = urllib.request.Request(reg["upload"]["url"], paper, {"Content-Type": "application/pdf"}, method="PUT")
urllib.request.urlopen(req).read()
user.call("POST", f"/api/v1/projects/{pid}/documents/{doc}/complete")
for _ in range(300):
    s, st = user.call("GET", f"/api/v1/projects/{pid}/documents/{doc}/status")
    if st["status"] in ("READY", "PARTIAL", "FAILED") and st.get("jobStatus") in ("SUCCEEDED", "FAILED"):
        break
    time.sleep(1)
check("paper ingested", st["status"] == "READY", st["status"])

# Notes: one visible to agents, one private.
s, visible = user.call("POST", f"/api/v1/projects/{pid}/notes",
                       {"title": "Scope", "body": "Only irrigated lowland studies.", "visibleToAgents": True})
s, hidden = user.call("POST", f"/api/v1/projects/{pid}/notes",
                      {"title": "Private", "body": "Reviewer gossip.", "visibleToAgents": False})
# A conversation with more than six earlier messages, so the runtime must summarise the oldest.
s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations",
                    {"agentId": "literature-review", "title": "Blast resistance"})
for i in range(1, 9):
    user.call("POST", f"/api/v1/conversations/{conv['id']}/messages", {"content": f"Earlier remark number {i}"})


def execute(question):
    s, run = user.call("POST", f"/api/v1/projects/{pid}/executions",
                       {"agentId": "literature-review", "conversationId": conv["id"],
                        "input": {"question": question, "document_ids": [doc]}},
                       {"Idempotency-Key": str(uuid.uuid4())})
    assert s == 202, (s, run)
    for _ in range(120):
        s, view = user.call("GET", f"/api/v1/executions/{run['executionId']}")
        if view["status"] in ("COMPLETED", "FAILED", "CANCELLED"):
            return run["executionId"], view
        time.sleep(1)
    return run["executionId"], view


eid, view = execute("How does resistance affect blast severity?")
check("first run COMPLETED", view["status"] == "COMPLETED", view["status"])
s, found = user.call("GET", f"/api/v1/projects/{pid}/findings?executionId={eid}")
items = found["items"]
check("claims stored as PROPOSED findings", items and all(f["reviewStatus"] == "PROPOSED" for f in items),
      f"{len(items)} finding(s)")
supported = [f for f in items if f["findingType"] == "SUPPORTED"]
check("fake run yields SUPPORTED findings", bool(supported), ", ".join(sorted(f["findingType"] for f in items)))
s, detail = user.call("GET", f"/api/v1/projects/{pid}/findings/{supported[0]['findingId']}")
ev = detail["evidence"][0]
check("evidence located, hashed, judged and cited", ev["quoteLocated"] and len(ev["quoteSha256"]) == 64
      and ev["supportVerdict"] == "SUPPORTS" and ev["page"] >= 1 and ev["documentId"] == doc
      and ev["title"] == "Rice Blast Resistance in Irrigated Fields", json.dumps(ev)[:200])
verifier = psql(f"SELECT DISTINCT verifier->>'method' FROM finding_evidence WHERE finding_id = "
                f"'{supported[0]['findingId']}';")
check("verdict came from the judge", verifier == "llm-judge", verifier)

manifest = json.loads(psql(f"SELECT context_manifest FROM agent_executions WHERE id = '{eid}';"))
check("manifest: visible note only, hybrid retrieval",
      manifest.get("noteIds") == [visible["noteId"]] and manifest.get("retrieval") == "HYBRID",
      json.dumps({k: manifest.get(k) for k in ("noteIds", "retrieval")}))
summary = psql(f"SELECT summary_through_seq || '|' || coalesce(summary, '') FROM conversations "
               f"WHERE id = '{conv['id']}';")
check("rolling summary written by the runtime", summary.startswith("2|") and "Earlier remark number 1" in summary,
      summary[:80])

# Review: approve the first SUPPORTED finding, reject the INTERPRETATION one.
s, r = user.call("POST", f"/api/v1/projects/{pid}/findings/{supported[0]['findingId']}/approve",
                 {"version": 0, "note": "checked"})
check("approve", s == 200 and r["reviewStatus"] == "APPROVED", f"{s} {r}")
s, r = user.call("POST", f"/api/v1/projects/{pid}/findings/{supported[0]['findingId']}/reject", {"version": 0})
check("stale version -> 409 VERSION_CONFLICT", s == 409 and r["code"] == "VERSION_CONFLICT", f"{s}")
interp = [f for f in items if f["findingType"] == "INTERPRETATION"]
if interp:
    s, r = user.call("POST", f"/api/v1/projects/{pid}/findings/{interp[0]['findingId']}/reject",
                     {"version": 0, "note": "too broad"})
    check("reject", s == 200 and r["reviewStatus"] == "REJECTED", f"{s}")

# Sources and search.
s, sources = user.call("GET", f"/api/v1/projects/{pid}/sources")
src = sources["items"][0]
check("the paper's source is listed", src["title"] == "Rice Blast Resistance in Irrigated Fields"
      and src["verificationStatus"] == "UNVERIFIED", src["title"])
s, r = user.call("PATCH", f"/api/v1/projects/{pid}/sources/{src['sourceId']}", {"inclusion": "INCLUDED"})
check("source included", s == 200 and r["inclusion"] == "INCLUDED", f"{s}")
s, r = user.call("POST", f"/api/v1/projects/{pid}/knowledge/search", {"query": "fungicide schedule severity"})
types = {i["type"] for i in r["items"]}
check("search: hybrid (not degraded), passages found", s == 200 and not r["degraded"] and "PASSAGE" in types,
      f"degraded={r.get('degraded')} types={sorted(types)} model={r.get('embeddingModel')}")
s, r = user.call("POST", f"/api/v1/projects/{pid}/knowledge/search", {"query": "irrigated lowland", "types": ["NOTE"]})
check("search: notes", [i["title"] for i in r["items"]] == ["Scope"], json.dumps(r["items"])[:120])

# The second run sees the approved finding, never the rejected one.
eid2, view2 = execute("Summarise what we know about resistance.")
check("second run COMPLETED", view2["status"] == "COMPLETED", view2["status"])
m2 = json.loads(psql(f"SELECT context_manifest FROM agent_executions WHERE id = '{eid2}';"))
check("second run's context holds the approved finding only", m2.get("findingIds") == [supported[0]["findingId"]],
      str(m2.get("findingIds")))

print(f"\n{time.time() - started:.0f} s")
print("all checks passed" if not failures else f"{len(failures)} failed: {failures}")
sys.exit(1 if failures else 0)
