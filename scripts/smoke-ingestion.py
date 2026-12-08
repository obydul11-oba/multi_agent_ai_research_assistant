#!/usr/bin/env python3
# Live check for U10 (Workflow A of Ch.27.1, Ch.22): API + ingestion worker + Postgres + Redis + SeaweedFS.
# Needs scripts/dev-up.sh, scripts/run-api.sh and scripts/run-ingestion-worker.sh.
# Run with the runtime's environment (it uses the test PDF generator and pypdf):
#   cd backend/agent-runtime && uv run python ../../scripts/smoke-ingestion.py [base-url]
"""Uploads a paper, a paper with a page without text, a password-protected PDF and a new version, and checks the
documents become READY, PARTIAL and FAILED with chunks, vectors, metadata and stale evidence as Ch.22 describes."""
import hashlib, io, json, subprocess, sys, time, urllib.error, urllib.request, uuid
from pathlib import Path

from pypdf import PdfReader, PdfWriter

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


def raw(method, url, data=None, headers=None):
    req = urllib.request.Request(url, data=data, method=method, headers=headers or {})
    try:
        with urllib.request.urlopen(req) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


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


user = Client()
email = f"ingest-{uuid.uuid4()}@example.org"
assert user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "ingest"})[0] == 201
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Ingestion smoke", "researchTopic": "rice blast"})
pid = project["id"]


def upload(filename, data, doc=None):
    body = {"filename": filename, "sizeBytes": len(data), "mimeType": "application/pdf",
            "sha256": hashlib.sha256(data).hexdigest()}
    path = f"/api/v1/projects/{pid}/documents" + (f"/{doc}/versions" if doc else "")
    s, reg = user.call("POST", path, body)
    assert s == 201, (s, reg)
    doc = doc or reg["documentId"]
    assert raw("PUT", reg["upload"]["url"], data, {"Content-Type": "application/pdf"})[0] == 200
    s, b = user.call("POST", f"/api/v1/projects/{pid}/documents/{doc}/complete")
    assert s == 202, (s, b)
    return doc


def settle(doc, want_version=None, timeout=300):
    last = None
    for _ in range(timeout):
        s, last = user.call("GET", f"/api/v1/projects/{pid}/documents/{doc}/status")
        if last["status"] in ("READY", "PARTIAL", "FAILED") and last.get("jobStatus") in ("SUCCEEDED", "FAILED") \
                and (want_version is None or last["versionNo"] == want_version):
            return last
        time.sleep(1)
    return last


def encrypted(data):
    w = PdfWriter(clone_from=PdfReader(io.BytesIO(data)))
    w.encrypt(user_password="open-me", owner_password="owner", algorithm="AES-256")
    out = io.BytesIO()
    w.write(out)
    return out.getvalue()


started = time.time()
paper = sample_paper(body_pages=4)
scanned = sample_paper(body_pages=1, scanned_pages=2)
locked = encrypted(sample_paper(body_pages=1))
d_paper = upload("Rice blast resistance.pdf", paper)
d_scanned = upload("Scanned appendix.pdf", scanned)
d_locked = upload("Locked.pdf", locked)

st = settle(d_paper)
check("paper READY", st["status"] == "READY" and st["stage"] == "DONE" and st["pageCount"] == 6, str(st))
version = psql(f"SELECT current_version_id FROM documents WHERE id = '{d_paper}';")
rows = psql(f"SELECT count(*), count(*) FILTER (WHERE active), count(DISTINCT e.embedding_model), "
            f"min(e.embedding_model), count(*) FILTER (WHERE c.chunk_type = 'REFERENCE') "
            f"FROM document_chunks c JOIN chunk_embeddings e ON e.chunk_id = c.id "
            f"WHERE c.document_version_id = '{version}';").split("|")
check("chunks stored, active, one vector each", int(rows[0]) >= 4 and rows[0] == rows[1] and rows[2] == "1", str(rows))
check("vectors from the configured model", rows[3] in ("fake-hash-1024-v1", "BAAI/bge-m3"), rows[3])
check("references are REFERENCE chunks", rows[4] == "1", rows[4])
check("raw extraction saved", psql(f"SELECT extracted_text_key FROM document_versions WHERE id = '{version}';")
      .endswith("v1.extract.json"))
quality = json.loads(psql(f"SELECT quality_report FROM document_versions WHERE id = '{version}';"))
check("quality report records parser and chunk types", quality["parser"] in ("docling", "pypdf")
      and quality["chunkTypes"].get("REFERENCE") == 1, f"parser {quality['parser']}")
source = json.loads(psql(f"SELECT row_to_json(x) FROM (SELECT s.title, s.doi, s.publication_year AS year, s.verification_status "
                         f"FROM project_sources s JOIN documents d ON d.source_id = s.id "
                         f"WHERE d.id = '{d_paper}') x;"))
check("source enriched from the paper, still UNVERIFIED",
      source == {"title": "Rice Blast Resistance in Irrigated Fields", "doi": "10.1234/rice.2021.0042",
                 "year": 2022 if quality["parser"] == "docling" else source["year"],
                 "verification_status": "UNVERIFIED"}, str(source))
hits = psql(f"SELECT count(*) FROM document_chunks WHERE document_version_id = '{version}' AND active "
            f"AND tsv @@ websearch_to_tsquery('english', 'fungicide schedule');")
check("full-text index finds the passage", int(hits) >= 1, hits)

st = settle(d_scanned)
check("pages without text: PARTIAL with a warning", st["status"] == "PARTIAL"
      and any("no extractable text" in w for w in st["warnings"]), str(st))

st = settle(d_locked)
check("password-protected PDF: FAILED, not retried", st["status"] == "FAILED" and st["errorCode"] == "FILE_REJECTED"
      and psql(f"SELECT attempt_count FROM ingestion_jobs j JOIN document_versions v ON v.id = j.document_version_id "
               f"WHERE v.document_id = '{d_locked}';") == "1", str(st))
check("readable reason", st.get("errorMessage") == "The PDF is password-protected", str(st.get("errorMessage")))

# A finding citing v1, then a new version: v2 becomes current, v1 chunks go inactive, the finding goes stale.
chunk = psql(f"SELECT id FROM document_chunks WHERE document_version_id = '{version}' AND chunk_type = 'TEXT' "
             f"ORDER BY ordinal LIMIT 1;")
owner = psql(f"SELECT id FROM users WHERE email = '{email}';")
finding = psql(f"""INSERT INTO research_findings (project_id, created_by_user_id, finding_type, category, statement)
                   VALUES ('{pid}', '{owner}', 'SUPPORTED', 'RESULT', 'Resistant cultivars cut severity')
                   RETURNING id;""").splitlines()[0]
psql(f"""INSERT INTO finding_evidence (project_id, finding_id, chunk_id, relation, quote, quote_sha256, quote_located)
         VALUES ('{pid}', '{finding}', '{chunk}', 'SUPPORTS', 'severity', repeat('d', 64), true);""")
upload("Rice blast resistance.pdf", sample_paper(body_pages=2), d_paper)
st = settle(d_paper, want_version=2)
check("version 2 READY and current", st["status"] == "READY" and st["versionNo"] == 2, str(st))
check("version 1 chunks inactive", psql(f"SELECT count(*) FROM document_chunks WHERE document_version_id = "
                                        f"'{version}' AND active;") == "0")
check("finding citing version 1 is stale", psql(f"SELECT stale FROM research_findings WHERE id = '{finding}';")
      == "t")
print(f"\n{time.time() - started:.0f} s")
print("all checks passed" if not failures else f"{len(failures)} failed: {failures}")
sys.exit(1 if failures else 0)
