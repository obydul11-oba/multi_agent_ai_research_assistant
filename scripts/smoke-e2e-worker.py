#!/usr/bin/env python3
# Live end-to-end check for U07 (Workflow C, Ch.27): API + worker + Postgres + Redis, fake LLM.
# Needs scripts/run-api.sh, scripts/run-worker.sh and an activated catalog (scripts/publish-catalog.sh --activate).
# Usage: scripts/smoke-e2e-worker.py [http://localhost:8080]
# Ingestion arrives in U08-U10, so the two READY documents and their chunks are written straight into Postgres
# through `docker exec` (the compose container rw-postgres-1, credentials from .env).
"""Starts a Literature Review run and follows it over SSE to COMPLETED; then checks what was stored (stdlib only)."""
import json, os, subprocess, sys, time, urllib.error, urllib.request, uuid
from pathlib import Path

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080"
ROOT = Path(__file__).resolve().parents[1]
ENV = dict(line.split("=", 1) for line in (ROOT / ".env").read_text().splitlines()
           if line and not line.startswith("#") and "=" in line)
TEXTS = [
    "The proposed convolutional model reached 91.2 percent accuracy on the held-out rice field images.",
    "Images were collected over two seasons in three districts, with 4,200 labelled leaf photographs in total.",
    "A random forest baseline trained on colour histograms reached 78.5 percent accuracy on the same split.",
    "The authors note that performance dropped under heavy cloud cover and for early-stage infections.",
]
failures = []


def check(label, ok, detail=""):
    print(f"{'PASS' if ok else 'FAIL'}  {label}" + (f": {detail}" if detail else ""))
    if not ok:
        failures.append(label)


def psql(sql):
    out = subprocess.run(["docker", "exec", "-i", "rw-postgres-1", "psql", "-U", ENV["POSTGRES_USER"], "-d",
                          ENV["POSTGRES_DB"], "-v", "ON_ERROR_STOP=1", "-qtA"], input=sql, text=True,
                         capture_output=True, check=True)
    return out.stdout.strip()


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

    def stream(self, path, timeout_s=120):
        """Yields (event, data) from an SSE stream until it closes."""
        req = urllib.request.Request(BASE + path, headers={"Cookie": self.cookie, "Accept": "text/event-stream"})
        with urllib.request.urlopen(req, timeout=timeout_s) as r:
            event, data = None, []
            for raw in r:
                line = raw.decode().rstrip("\n")
                if line.startswith("event:"):
                    event = line[6:].strip()
                elif line.startswith("data:"):
                    data.append(line[5:].strip())
                elif not line and data:
                    yield event, json.loads("\n".join(data))
                    event, data = None, []


user = Client()
email = f"e2e-{uuid.uuid4()}@example.org"
s, b = user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "e2e"})
assert s == 201, (s, b)
user_id = b["id"]
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
assert s == 200, (s, b)
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "E2E worker", "researchTopic": "rice disease detection"})
assert s == 201, (s, project)
pid = project["id"]
s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations",
                    {"agentId": "literature-review", "title": "Compare the papers"})
assert s == 201, (s, conv)

docs = []
for i, pair in enumerate([TEXTS[:2], TEXTS[2:]]):
    doc = psql(f"INSERT INTO documents (project_id, uploaded_by, filename, status) "
               f"VALUES ('{pid}', '{user_id}', 'paper-{i}.pdf', 'READY') RETURNING id;")
    ver = psql(f"INSERT INTO document_versions (project_id, document_id, version_no, object_key, sha256, size_bytes,"
               f" mime_type, page_count) VALUES ('{pid}', '{doc}', 1, 'e2e/{doc}', repeat('b', 64), 1000,"
               f" 'application/pdf', 10) RETURNING id;")
    psql(f"UPDATE documents SET current_version_id = '{ver}' WHERE id = '{doc}';")
    for n, text in enumerate(pair, 1):
        psql(f"INSERT INTO document_chunks (project_id, document_version_id, ordinal, chunk_type, section_path,"
             f" page_start, page_end, content, token_count) VALUES ('{pid}', '{ver}', {n}, 'TEXT', 'Results',"
             f" {n + 2}, {n + 2}, $t${text}$t$, 30);")
    docs.append(doc)
chunk_ids = set(psql(f"SELECT string_agg(id::text, ',') FROM document_chunks WHERE project_id = '{pid}';").split(","))
check("seeded 2 READY documents with 4 chunks", len(chunk_ids) == 4)

started = time.monotonic()
s, run = user.call("POST", f"/api/v1/projects/{pid}/executions",
                   {"agentId": "literature-review", "conversationId": conv["id"],
                    "input": {"question": "How accurate are the rice disease models?", "document_ids": docs}},
                   {"Idempotency-Key": str(uuid.uuid4())})
check("start returns 202", s == 202, f"{s} {run}")
eid = run["executionId"]

statuses, stages = [], []
for event, data in user.stream(f"/api/v1/executions/{eid}/events"):
    if event == "execution.status":
        statuses.append(data.get("status"))
    elif event == "execution.stage":
        stages.append(data.get("name"))
elapsed = time.monotonic() - started
check("SSE status sequence", statuses[-1:] == ["COMPLETED"] and "RUNNING" in statuses, " -> ".join(statuses))
# U13: Literature Review reads each document on its own before the synthesis call.
check("SSE stages", stages[:3] == ["retrieving_context", "reading_documents", "reasoning"], ", ".join(stages))
check("finished within 30 s", elapsed < 30, f"{elapsed:.1f} s")

s, view = user.call("GET", f"/api/v1/executions/{eid}")
output = (view or {}).get("output") or {}
claims = (output.get("payload") or {}).get("claims", [])
supported = [c for c in claims if c["finding_type"] == "SUPPORTED"]
check("output has SUPPORTED claims", bool(supported), f"{len(supported)} of {len(claims)}")
cited = {e["chunk_id"] for c in supported for e in c["evidence"]}
check("every cited chunk is one of the seeded chunks", bool(cited) and cited <= chunk_ids)
check("rendered markdown stored", bool(output.get("renderedMarkdown")))

manifest = json.loads(psql(f"SELECT context_manifest FROM agent_executions WHERE id = '{eid}';") or "{}")
given = set(manifest.get("chunkIds", []))
check("context manifest lists the retrieved chunks, incl. every cited one", cited <= given <= chunk_ids,
      f"{len(given)} chunk(s)")
usage = int(psql(f"SELECT count(*) FROM llm_usage WHERE execution_id = '{eid}';"))
check("llm_usage recorded", usage >= 1, str(usage))
checkpoints = int(psql(f"SELECT count(*) FROM agent_rt.checkpoints WHERE thread_id = '{eid}';"))
check("checkpoints written by the runtime role", checkpoints >= 1, str(checkpoints))
s, msgs = user.call("GET", f"/api/v1/conversations/{conv['id']}/messages")
agent_msgs = [m for m in (msgs or {}).get("items", []) if m["authorType"] == "AGENT" and m["executionId"] == eid]
check("agent message posted to the conversation", len(agent_msgs) == 1)

print("\nall checks passed" if not failures else f"\n{len(failures)} failed: {failures}")
sys.exit(1 if failures else 0)
