#!/usr/bin/env python3
# Live check for U19 (Dataset Discovery and Statistical Analysis agents, Ch.12.8-12.9; CSV data files, FR-18):
# API + runtime + agent worker, fake LLM, catalog activated (1.1.0 of both agents). Needs scripts/dev-up.sh,
# run-api.sh, run-runtime.sh, run-worker.sh and scripts/publish-catalog.sh --activate. Run with:
#   cd backend/agent-runtime && uv run python ../../scripts/smoke-data-agents.py [base-url]
"""Uploads a CSV through the presigned flow and checks its profile; a ragged CSV is rejected with the reason and a
duplicate refused. A Statistical Analysis run on the file computes with statistical_compute (results equal to a
local SciPy run), keeps only tool numbers, builds a chart from the file and is rendered to Markdown; a run naming a
missing file is refused at start. A Dataset Discovery run lists only records its searches returned, with unknown
licences marked and the not-legal-advice limitation. The DATA_FILE prerequisite sees the ready file."""
import hashlib, json, subprocess, sys, time, urllib.error, urllib.request, uuid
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
email = f"data-{uuid.uuid4()}@example.org"
assert user.call("POST", "/api/v1/auth/register", {"email": email, "password": "correct horse battery staple",
                                                   "displayName": "data"})[0] == 201
s, b = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
user.csrf = b["csrfToken"]
s, project = user.call("POST", "/api/v1/projects", {"name": "Data smoke", "researchTopic": "rice yield"})
pid = project["id"]

A = [4.1, 4.4, 3.9, 4.6, 4.2, 4.0, 4.5, 4.3]
B = [5.0, 5.4, 4.8, 5.6, 5.1, 4.9, 5.3, 5.2]
CSV = ("plot,variety,yield\n" + "".join(f"{i},A,{y}\n" for i, y in enumerate(A, 1))
       + "".join(f"{i + 8},B,{y}\n" for i, y in enumerate(B, 1))).encode()


def upload(name, data):
    s, reg = user.call("POST", f"/api/v1/projects/{pid}/data-files", {
        "filename": name, "sizeBytes": len(data), "mimeType": "text/csv", "sha256": hashlib.sha256(data).hexdigest()})
    if s != 201:
        return s, reg
    req = urllib.request.Request(reg["upload"]["url"], data, {"Content-Type": "text/csv"}, method="PUT")
    with urllib.request.urlopen(req) as r:
        assert r.status == 200
    return user.call("POST", f"/api/v1/projects/{pid}/data-files/{reg['dataFile']['dataFileId']}/complete")


s, f = upload("trial.csv", CSV)
check("CSV upload profiled", s == 200 and f["status"] == "READY" and f["rowCount"] == 16
      and [c["type"] for c in f["columns"]] == ["INTEGER", "TEXT", "NUMBER"], json.dumps(f)[:200])
fid = f["dataFileId"]
s, dup = upload("copy.csv", CSV)
check("duplicate refused", s == 409 and dup["code"] == "DUPLICATE_DATA_FILE")
s, bad = upload("ragged.csv", b"a,b\n1,2,3\n")
check("ragged CSV rejected with the reason", s == 422 and "Row 2 has 3 values" in bad.get("detail", json.dumps(bad)))

variables = [{"name": "yield", "type": "CONTINUOUS", "role": "OUTCOME"},
             {"name": "variety", "type": "NOMINAL", "role": "GROUPING"}]
s, conv = user.call("POST", f"/api/v1/projects/{pid}/conversations", {"agentId": "statistical-analysis", "title": "x"})
s, refused = user.call("POST", f"/api/v1/projects/{pid}/executions", {
    "agentId": "statistical-analysis", "conversationId": conv["id"], "input": {
        "question": "Does B yield more than A?", "design": "Trial", "variables": variables,
        "data_file_id": str(uuid.uuid4())}}, {"Idempotency-Key": str(uuid.uuid4())})
check("a run naming a missing file is refused at start", s == 400, str(s))

eid, view = execute("statistical-analysis", {"question": "Does variety B yield more than variety A?",
                                             "design": "Randomised field trial", "variables": variables,
                                             "data_file_id": fid}, "Yield")
out = (view.get("output") or {}).get("payload") or {}
check("statistics run completed", view["status"] == "COMPLETED", view["status"])
results = {r["function"]: r for r in out.get("computed_results", [])}
check("computed with statistical_compute", {"descriptive", "welch_t_test", "shapiro_wilk"} <= set(results),
      str(list(results)))
from scipy import stats as sps   # noqa: E402  (the runtime's environment has SciPy)
ref = sps.ttest_ind(A, B, equal_var=False)
got = results.get("welch_t_test", {}).get("result", {})
check("Welch t equals a local SciPy run", abs(got.get("statistic", 0) - ref.statistic) < 1e-4
      and abs(got.get("p_value", 1) - ref.pvalue) < 1e-9 + ref.pvalue * 1e-4, f"{got.get('statistic')} vs {ref.statistic}")
check("no ungrounded numbers", not any(x.startswith("Numbers not produced") for x in out.get("limitations", [])))
chart = out.get("chart_spec") or {}
check("chart built from the file", chart.get("data", {}).get("values", [{}])[0].get("mean_yield") == 4.25,
      json.dumps(chart)[:200])
check("several tests get a multiple-comparisons note", bool(out.get("multiple_comparisons_note")))
md = psql(f"SELECT rendered_markdown FROM execution_outputs WHERE execution_id = '{eid}';")
check("rendered Markdown has the statistics", "## Recommended test" in md and "## Computed results" in md)
s, gone = user.call("DELETE", f"/api/v1/projects/{pid}/data-files/{fid}")
check("a finished run no longer blocks deletion", s == 204, str(s))

eid, view = execute("dataset-discovery", {"task_description": "Rice leaf disease images for classification",
                                          "licence_constraints": ["cc-by-4.0"]}, "Datasets")
out = (view.get("output") or {}).get("payload") or {}
check("dataset run completed", view["status"] == "COMPLETED", view["status"])
ds = out.get("datasets", [])
check("datasets listed from the search", len(ds) > 0 and out.get("search_log", [{}])[0].get("provider") == "fake")
unknown = [d for d in ds if d["licence"] == "UNKNOWN"]
check("unknown licences marked, never inferred", all("licence" in d["unknown_fields"] for d in unknown))
check("constraint notes for licences that do not fit",
      any(n for d in ds for n in d.get("constraint_notes", []) if "not among the requested" in n))
check("not-legal-advice limitation", any("not legal advice" in x for x in out.get("limitations", [])))

print(f"\n{'ALL PASSED' if not failures else f'{len(failures)} FAILED'}")
sys.exit(1 if failures else 0)
