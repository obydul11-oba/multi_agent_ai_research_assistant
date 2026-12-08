#!/usr/bin/env python3
# Live check for U09 (Workflow A steps 1-3, Ch.15.3, Ch.20.10): API + Postgres + Redis + SeaweedFS.
# Needs scripts/dev-up.sh and scripts/run-api.sh (schedulers on: the ingest relay and the purge run by themselves).
# Usage: scripts/smoke-documents.py [base-url]
"""Registers a PDF, uploads it to the presigned URL, completes, reads it back, deletes it and waits for the purge."""
import hashlib, json, subprocess, sys, time, urllib.error, urllib.request, uuid
from pathlib import Path

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080"
ROOT = Path(__file__).resolve().parents[1]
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


def redis(*args):
    return subprocess.run(["docker", "exec", "rw-redis-1", "redis-cli", *args], text=True, capture_output=True,
                          check=True).stdout


def raw(method, url, data=None, headers=None):
    req = urllib.request.Request(url, data=data, method=method, headers=headers or {})
    try:
        with urllib.request.urlopen(req) as r:
            return r.status, r.read(), r.headers
    except urllib.error.HTTPError as e:
        return e.code, e.read(), e.headers


class Client:
    def __init__(self):
        self.cookie = self.csrf = None

    def call(self, method, path, body=None):
        h = {"Content-Type": "application/json"}
        if self.csrf:
            h["X-CSRF-Token"] = self.csrf
        if self.cookie:
            h["Cookie"] = self.cookie
        s, b, headers = raw(method, BASE + path, None if body is None else json.dumps(body).encode(), h)
        sc = headers.get("Set-Cookie")
        if sc and sc.startswith("rw_session="):
            self.cookie = sc.split(";", 1)[0]
        return s, (json.loads(b) if b else None)


user = Client()
email = f"docs-{uuid.uuid4()}@example.org"
s, b = user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "docs"})
assert s == 201, (s, b)
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
assert s == 200, (s, b)
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Documents smoke", "researchTopic": "rice disease"})
assert s == 201, (s, project)
pid = project["id"]

pdf = (b"%PDF-1.7\n1 0 obj << /Type /Catalog >> endobj\n% smoke " + uuid.uuid4().bytes.hex().encode()
       + b"\n%%EOF\n")
sha = hashlib.sha256(pdf).hexdigest()
reg_body = {"filename": "Rice blast survey.pdf", "sizeBytes": len(pdf), "mimeType": "application/pdf", "sha256": sha}

s, reg = user.call("POST", f"/api/v1/projects/{pid}/documents", reg_body)
check("register 201 with a presigned PUT", s == 201 and reg["upload"]["method"] == "PUT"
      and reg["upload"]["expiresInSeconds"] == 600, str(s))
doc = reg["documentId"]
url = reg["upload"]["url"]
check("key is projects/{p}/documents/{d}/v1.pdf", f"/projects/{pid}/documents/{doc}/v1.pdf" in url)

s, b = user.call("POST", f"/api/v1/projects/{pid}/documents", reg_body)
check("same file again: 409 DUPLICATE_DOCUMENT", s == 409 and b["code"] == "DUPLICATE_DOCUMENT"
      and b["documentId"] == doc, str(s))
s, b = user.call("POST", f"/api/v1/projects/{pid}/documents", reg_body | {"filename": "x.docx",
                                                                       "mimeType": "application/msword"})
check("not a PDF: 415", s == 415, str(s))
s, b = user.call("POST", f"/api/v1/projects/{pid}/documents", reg_body | {"sizeBytes": 50 * 1024 * 1024 + 1})
check("over 50 MB: 413", s == 413, str(s))

s, b = user.call("POST", f"/api/v1/projects/{pid}/documents/{doc}/complete")
check("complete before upload: 409 UPLOAD_MISSING", s == 409 and b["code"] == "UPLOAD_MISSING", str(s))

s, _, _ = raw("PUT", url, pdf + b"extra", {"Content-Type": "application/pdf"})
check("presigned PUT refuses another size", s == 403, str(s))
s, _, _ = raw("PUT", url, pdf, {"Content-Type": "application/pdf"})
check("presigned PUT stores the file", s == 200, str(s))

before = int(redis("XLEN", "rw:ingestion-commands").strip() or 0)
s, b = user.call("POST", f"/api/v1/projects/{pid}/documents/{doc}/complete")
check("complete 202 PROCESSING", s == 202 and b["status"] == "PROCESSING", f"{s} {b}")
job = psql(f"SELECT j.id FROM ingestion_jobs j JOIN document_versions v ON v.id = j.document_version_id "
           f"WHERE v.document_id = '{doc}';")
# A running ingestion worker may already have picked the job up (U10), so later states count too.
job_status = psql(f"SELECT status FROM ingestion_jobs WHERE id = '{job}';")
check("ingestion job QUEUED (or already taken by a worker)", job_status in ("QUEUED", "RUNNING", "FAILED",
                                                                          "SUCCEEDED"), job_status)
check("PAPER source linked", psql(f"SELECT s.source_type FROM project_sources s JOIN documents d ON d.source_id = s.id "
                                  f"WHERE d.id = '{doc}';") == "PAPER")
published = False
for _ in range(20):   # the relay runs every 500 ms
    if job in redis("XRANGE", "rw:ingestion-commands", "-", "+"):
        published = True
        break
    time.sleep(0.5)
check("INGEST command relayed to rw:ingestion-commands", published
      and int(redis("XLEN", "rw:ingestion-commands").strip()) > before)

s, st = user.call("GET", f"/api/v1/projects/{pid}/documents/{doc}/status")
# With an ingestion worker running (U10) the stub PDF is rejected within a second; without one it waits at VALIDATE.
check("status PROCESSING at VALIDATE (or rejected by a running worker)", s == 200 and st["stage"] == "VALIDATE" and (
      st["status"] == "PROCESSING" or (st["status"] == "FAILED" and st["errorCode"] == "FILE_REJECTED")), str(st))
s, lst = user.call("GET", f"/api/v1/projects/{pid}/documents")
check("listed", s == 200 and [i["documentId"] for i in lst["items"]] == [doc])
s, c = user.call("GET", f"/api/v1/projects/{pid}/documents/{doc}/content")
check("content URL 300 s", s == 200 and c["expiresInSeconds"] == 300)
s, body, headers = raw("GET", c["url"])
check("content downloads the same bytes as an attachment", s == 200 and body == pdf
      and headers.get("Content-Disposition", "").startswith("attachment"))

s, b = user.call("DELETE", f"/api/v1/projects/{pid}/documents/{doc}")
check("delete 202 DELETING", s == 202 and b["status"] == "DELETING" and b["affectedFindings"] == 0, str(b))
s, _ = user.call("GET", f"/api/v1/projects/{pid}/documents/{doc}/status")
check("deleted document is 404 at once", s == 404)
check("ingestion job cancelled (or already finished)",
      psql(f"SELECT status FROM ingestion_jobs WHERE id = '{job}';") in ("CANCELLED", "FAILED"))
gone = False
for _ in range(30):   # the purge runs every 10 s
    if psql(f"SELECT count(*) FROM documents WHERE id = '{doc}';") == "0":
        gone = True
        break
    time.sleep(1)
check("purge removed the rows", gone)
s, _, _ = raw("GET", c["url"])
check("purge removed the file", s == 404, str(s))

print("\nall checks passed" if not failures else f"\n{len(failures)} failed: {failures}")
sys.exit(1 if failures else 0)
