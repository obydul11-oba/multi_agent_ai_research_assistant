#!/usr/bin/env python3
# Live check for U20 (Academic Writing and Critical Reviewer agents, Ch.12.10-12.11, Ch.24.4-24.5): API + runtime +
# agent worker + ingestion worker, fake LLM, catalog activated (1.1.0 of both agents). Needs scripts/dev-up.sh,
# run-api.sh, run-runtime.sh, run-worker.sh, run-ingestion-worker.sh and scripts/publish-catalog.sh --activate.
#   cd backend/agent-runtime && uv run python ../../scripts/smoke-writing-agents.py [base-url]
"""A Research Discovery run fills the project's sources. Academic Writing revises a draft limited to one of them: it
cites it by key, the invented citation and unknown key become [needs source], the uncited factual sentence is
marked, references and the disclosure are set, and the stored Markdown carries them; a source id from outside the
project is refused at start. Critical Reviewer reviews the draft (issues located, no verdict, the fake DOI found
NOT_FOUND by its tool, a proposal to revise it with Academic Writing) and an uploaded paper read whole (pages from
the passages, its DOI checked)."""
import hashlib, json, subprocess, sys, textwrap, time, urllib.error, urllib.request, uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend" / "agent-runtime" / "tests"))
from pdfgen import build_pdf  # noqa: E402

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080"
ENV = dict(line.split("=", 1) for line in (ROOT / ".env").read_text().splitlines()
           if line and not line.startswith("#") and "=" in line)
failures = []

DRAFT = ("Rice blast reduces yields in irrigated systems. Alternate wetting and drying lowered incidence by 38% in "
         "two seasons. In this paper we compare water regimes.")
REVIEW_DRAFT = ("Irrigation strategy strongly affects blast severity in lowland rice. Yields rose by 40% in all "
                "treated fields, which proves that the regime causes higher yields. Details are in "
                "doi:10.5555/fake.missing and in the appendix.")
PAPER = {"Abstract": "We compared blast severity under two water regimes in twelve farmer fields.",
         "Methods": "Fields were chosen by the farmers themselves and scored weekly for lesion counts.",
         "Results": "Severity fell by 31% under alternate wetting and drying in every field we observed.",
         "References": "Smith, J. (2019). Blast and water. Plant Pathology. doi:10.5555/fake.paper.ref"}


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


def start(agent, input_, title):
    s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations", {"agentId": agent, "title": title})
    return user.call("POST", f"/api/v1/projects/{pid}/executions",
                     {"agentId": agent, "conversationId": conv["id"], "input": input_},
                     {"Idempotency-Key": str(uuid.uuid4())})


def execute(agent, input_, title):
    s, run = start(agent, input_, title)
    assert s == 202, (s, run)
    return run["executionId"], wait(run["executionId"])


user = Client()
email = f"writing-{uuid.uuid4()}@example.org"
assert user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "writing"})[0] == 201
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Writing smoke", "researchTopic": "rice blast water"})
pid = project["id"]

s, agents = user.call("GET", "/api/v1/agents")
versions = {a["agentId"]: a["version"] for a in agents["items"]}
check("both agents listed at 1.1.0", versions.get("academic-writing") == "1.1.0"
      and versions.get("critical-reviewer") == "1.1.0",
      str({k: versions.get(k) for k in ("academic-writing", "critical-reviewer")}))

# ---- sources from Research Discovery ----------------------------------------------------------------------------
_, view = execute("research-discovery", {"query": "rice blast irrigation", "max_results": 5}, "Find papers")
s, sources = user.call("GET", f"/api/v1/projects/{pid}/sources?limit=100")
items = [x for x in sources.get("items", []) if x["inclusion"] != "EXCLUDED" and not x.get("duplicateOfId")]
check("discovery filled the project's sources", view["status"] == "COMPLETED" and len(items) >= 2,
      f"{view['status']} {len(items)}")
chosen = items[0]

# ---- Academic Writing -------------------------------------------------------------------------------------------
wid, view = execute("academic-writing", {"section_type": "RESULTS", "draft_text": DRAFT, "citation_style": "apa",
                                         "allowed_source_ids": [chosen["sourceId"]]}, "Results section")
check("writing run COMPLETED", view["status"] == "COMPLETED", f"{view['status']} {view.get('error')}")
out = (view.get("output") or {}).get("payload") or {}
text = out.get("text", "")
check("cites the allowed source by key, nothing else", "[S1]" in text and "[S2]" not in text
      and [c.get("source_id") for c in out.get("citation_map", [])] == [chosen["sourceId"]], text[:200])
check("invented citation and unknown key replaced", "Smith et al." not in text and "[S99]" not in text
      and text.count("[needs source]") >= 3, text[-300:])
check("uncited factual sentence marked", "eaten in Asia [needs source]." in text)
check("references formatted from the source record", out.get("references", [""])[0].startswith("[S1] ")
      and str(chosen.get("year") or "") in out["references"][0], str(out.get("references"))[:200])
check("disclosure set by the platform", "responsible" in out.get("disclosure", ""))
md = psql(f"SELECT rendered_markdown FROM execution_outputs WHERE execution_id = '{wid}';")
check("stored Markdown has the text, disclosure and references", "## Text" in md and "> AI-assisted text" in md
      and "## References" in md and "## Needs a source" in md)
s, r = start("academic-writing", {"section_type": "ABSTRACT", "draft_text": DRAFT,
                                  "allowed_source_ids": [str(uuid.uuid4())]}, "Bad sources")
check("a source id from outside the project is refused", s == 400 and "sources not found" in (r or {}).get("detail", ""),
      f"{s} {r and r.get('detail')}")

# ---- Critical Reviewer on a draft -------------------------------------------------------------------------------
rid, view = execute("critical-reviewer", {"draft_text": REVIEW_DRAFT, "review_focus": ["causal claims"]}, "Review")
check("draft review COMPLETED", view["status"] == "COMPLETED", f"{view['status']} {view.get('error')}")
out = (view.get("output") or {}).get("payload") or {}
issues = out.get("issues", [])
check("every issue quotes the draft; the invented one removed", len(issues) == 2
      and all(i["location"]["quote"] in REVIEW_DRAFT for i in issues), str([i["location"]["quote"][:40] for i in issues]))
check("no verdict in the summary; not-a-decision limitation", "recommend" not in out.get("summary", "").lower()
      and any("not a peer-review decision" in x for x in out.get("limitations", [])))
rows = {c["reference"]: c for c in out.get("citation_checks", [])}
check("fake DOI NOT_FOUND by the agent's tool", rows.get("10.5555/fake.missing", {}).get("status") == "NOT_FOUND"
      and rows["10.5555/fake.missing"]["checked_by"] == "TOOL", json.dumps(rows)[:300])
check("a status no tool produced is not trusted", rows.get("Smith et al. (2019)", {}).get("checked_by") == "NOT_CHECKED")
s, hs = user.call("GET", f"/api/v1/projects/{pid}/handoffs?status=PROPOSED&sourceExecutionId={rid}")
h = (hs.get("items") or [{}])[0]
check("proposal to revise mapped to Academic Writing", h.get("suggestedAgentId") == "academic-writing"
      and (h.get("proposedInput") or {}).get("draft_text") == REVIEW_DRAFT, json.dumps(h)[:200])
md = psql(f"SELECT rendered_markdown FROM execution_outputs WHERE execution_id = '{rid}';")
check("stored Markdown has issues and citation checks", "## Issues" in md and "## Citation checks" in md)

# ---- Critical Reviewer on an uploaded paper -----------------------------------------------------------------------
lines = [(18, "Water regimes and rice blast")]
for heading, body in PAPER.items():
    lines.append((13, heading))
    lines += [(10, ln) for ln in textwrap.wrap(body, 95)]
data = build_pdf([lines], {"Title": "Water regimes and rice blast", "Author": "Smoke Test"})
s, reg = user.call("POST", f"/api/v1/projects/{pid}/documents",
                   {"filename": "water-regimes.pdf", "sizeBytes": len(data), "mimeType": "application/pdf",
                    "sha256": hashlib.sha256(data).hexdigest()})
urllib.request.urlopen(urllib.request.Request(reg["upload"]["url"], data, {"Content-Type": "application/pdf"},
                                              method="PUT")).read()
user.call("POST", f"/api/v1/projects/{pid}/documents/{reg['documentId']}/complete")
doc = reg["documentId"]
for _ in range(300):
    s, st = user.call("GET", f"/api/v1/projects/{pid}/documents/{doc}/status")
    if st["status"] in ("READY", "PARTIAL", "FAILED") and st.get("jobStatus") in ("SUCCEEDED", "FAILED"):
        break
    time.sleep(1)
check("paper ingested", st["status"] == "READY", st["status"])
did, view = execute("critical-reviewer", {"document_id": doc}, "Review paper")
check("document review COMPLETED", view["status"] == "COMPLETED", f"{view['status']} {view.get('error')}")
out = (view.get("output") or {}).get("payload") or {}
issues = out.get("issues", [])
check("issues located in the paper with pages", len(issues) >= 1 and all(i["location"].get("page") == 1
                                                                          for i in issues),
      str([(i["location"].get("page"), i["location"]["quote"][:30]) for i in issues]))
dois = {c.get("doi"): c for c in out.get("citation_checks", [])}
check("the paper's DOI is checked", dois.get("10.5555/fake.paper.ref", {}).get("status") == "NOT_FOUND",
      json.dumps(dois)[:300])
check("no revision proposed for a document", not out.get("handoffs"))

print("\nALL PASSED" if not failures else f"\n{len(failures)} FAILED: {failures}")
sys.exit(1 if failures else 0)
