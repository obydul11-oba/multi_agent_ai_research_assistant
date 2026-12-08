#!/usr/bin/env python3
# Live check for U13 (Literature Review, Ch.12.4, Ch.23.6): API + runtime + agent worker + ingestion worker +
# Postgres + Redis + SeaweedFS, fake LLM and embeddings. Needs scripts/dev-up.sh, run-api.sh, run-runtime.sh,
# run-worker.sh, run-ingestion-worker.sh and an activated catalog. Run with the runtime's environment:
#   cd backend/agent-runtime && uv run python ../../scripts/smoke-literature-review.py [base-url]
"""Generates the two papers of evals/agents/literature-review/gold-sample.json, ingests them, runs Literature Review
over both, checks the per-document matrix, summaries, synthesis, stages, export Markdown and findings, and scores the
run against the gold set."""
import hashlib, json, subprocess, sys, textwrap, time, urllib.error, urllib.request, uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend" / "agent-runtime" / "tests"))
sys.path.insert(0, str(ROOT / "backend" / "agent-runtime"))
from pdfgen import build_pdf  # noqa: E402
from agent_runtime.evals.review import score  # noqa: E402

GOLD = json.loads((ROOT / "evals/agents/literature-review/gold-sample.json").read_text())
FILLER = ("Observers recorded every plot at the same hour, and two reviewers checked each label before it was "
          "accepted into the study records. ") * 6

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


user = Client()
email = f"review-{uuid.uuid4()}@example.org"
assert user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "review"})[0] == 201
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Review smoke", "researchTopic": "rice blast detection"})
pid = project["id"]
started = time.time()

docs = []
for d in GOLD["documents"]:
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

s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations",
                    {"agentId": "literature-review", "title": "Compare detectors"})
s, run = user.call("POST", f"/api/v1/projects/{pid}/executions",
                   {"agentId": "literature-review", "conversationId": conv["id"],
                    "input": {"question": GOLD["question"], "document_ids": docs, "dimensions": GOLD["dimensions"]}},
                   {"Idempotency-Key": str(uuid.uuid4())})
assert s == 202, (s, run)
eid = run["executionId"]
for _ in range(180):
    s, view = user.call("GET", f"/api/v1/executions/{eid}")
    if view["status"] in ("COMPLETED", "FAILED", "CANCELLED"):
        break
    time.sleep(1)
check("review run COMPLETED", view["status"] == "COMPLETED", f"{view['status']} {view.get('errorCode')}")
out = (view.get("output") or {}).get("payload") or {}
matrix = out.get("matrix", [])
check("one matrix row per selected document, in order", [r["document_id"] for r in matrix] == docs,
      str([r["document_id"][:8] for r in matrix]))
check("every row has the four dimensions", all([c["dimension"] for c in r["cells"]] == GOLD["dimensions"]
                                               for r in matrix))
owner = dict(line.split("|") for line in psql(
    "SELECT c.id || '|' || v.document_id FROM document_chunks c JOIN document_versions v "
    f"ON v.id = c.document_version_id WHERE c.project_id = '{pid}';").splitlines())
cited_ok = all(owner.get(cid) == r["document_id"] for r in matrix for c in r["cells"] for cid in c["chunk_ids"])
reported = [c for r in matrix for c in r["cells"] if c["value"] != "not reported"]
check("reported cells cite chunks of their own document", cited_ok and all(c["chunk_ids"] for c in reported),
      f"{len(reported)} reported cell(s)")
check("paper summaries for both documents", [p["document_id"] for p in out.get("paper_summaries", [])] == docs)
check("synthesis: common findings", bool(out.get("common_findings")), str(out.get("common_findings")))
stages = psql(f"SELECT string_agg(payload->>'name', ',' ORDER BY seq) FROM execution_events "
              f"WHERE execution_id = '{eid}' AND event_type = 'execution.stage';")
check("documents read one by one before the synthesis", "reading_documents" in stages
      and stages.index("reading_documents") < stages.index("reasoning"), stages)
calls = psql(f"SELECT count(*) FROM llm_usage WHERE execution_id = '{eid}' AND purpose = 'agent';")
check("one extraction call per document plus the synthesis", calls == "3", calls)
md = psql(f"SELECT rendered_markdown FROM execution_outputs WHERE execution_id = '{eid}';")
check("export Markdown has the matrix with paper titles", "## Comparison matrix" in md
      and all(d["title"] in md for d in GOLD["documents"]), md[:120].replace("\n", " "))
s, found = user.call("GET", f"/api/v1/projects/{pid}/findings?executionId={eid}")
check("claims stored as PROPOSED findings", bool(found["items"]), f"{len(found['items'])} finding(s)")

checks = json.loads(psql(f"SELECT coalesce(json_agg(json_build_object('verdict', support_verdict)), '[]') "
                         f"FROM finding_evidence e JOIN research_findings f ON f.id = e.finding_id "
                         f"WHERE f.execution_id = '{eid}';"))
titles = {doc: d["title"] for doc, d in zip(docs, GOLD["documents"])}
result = score(GOLD, {"output": out, "titles": titles, "evidenceChecks": checks})
print("eval:", json.dumps({k: v for k, v in result.items() if k != "errors"}))
for e in result["errors"]:
    print("  cell miss:", e["document"][:30], e["dimension"], "->", (e["got"] or "")[:80])
check("eval: every document covered", result["document_coverage"] == 1.0, str(result["document_coverage"]))

print(f"\n{time.time() - started:.0f} s")
print("all checks passed" if not failures else f"{len(failures)} failed: {failures}")
sys.exit(1 if failures else 0)
