#!/usr/bin/env python3
# Live check for U21 on the development stack: API (started with MAIL_PROVIDER=smtp and FORWARD_HEADERS_STRATEGY=native),
# runtime, agent worker, Mailpit (infra/compose.yaml), catalog activated.
#   MAIL_PROVIDER=smtp FORWARD_HEADERS_STRATEGY=native scripts/run-api.sh
#   cd backend/agent-runtime && uv run python ../../scripts/smoke-hardening.py [base-url] [--worker-log FILE]
"""Email verification and password reset through real SMTP (Mailpit), sessions ended by a reset; trace id on responses,
in the audit log and in the worker's log for the run; readiness and liveness, and readiness going DOWN while Redis is
paused (fault injection) with liveness staying UP; Prometheus metrics; security headers; client IP from
X-Forwarded-For for rate limits (trusted from loopback)."""
import json
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ARGS = [a for i, a in enumerate(sys.argv[1:], 1)
        if not a.startswith("--") and sys.argv[i - 1] != "--worker-log"]
BASE = ARGS[0] if ARGS else "http://localhost:8080"
WORKER_LOG = sys.argv[sys.argv.index("--worker-log") + 1] if "--worker-log" in sys.argv else None
MAILPIT = "http://localhost:8025"
ENV = dict(line.split("=", 1) for line in (ROOT / ".env").read_text().splitlines()
           if line and not line.startswith("#") and "=" in line)
failures = []


def check(label, ok, detail=""):
    print(f"{'PASS' if ok else 'FAIL'}  {label}" + (f": {detail}" if detail else ""))
    if not ok:
        failures.append(label)


def psql(sql):
    return subprocess.run(["docker", "exec", "-i", "rw-postgres-1", "psql", "-U", ENV["POSTGRES_USER"], "-d",
                           ENV["POSTGRES_DB"], "-qtA"], input=sql, text=True, capture_output=True,
                          check=True).stdout.strip()


def http(method, url, body=None, headers=None):
    req = urllib.request.Request(url, None if body is None else json.dumps(body).encode(),
                                 {"Content-Type": "application/json", **(headers or {})}, method=method)
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return r.status, r.read(), r.headers
    except urllib.error.HTTPError as e:
        return e.code, e.read(), e.headers


class Client:
    def __init__(self):
        self.cookie = self.csrf = None

    def call(self, method, path, body=None, headers=None):
        h = dict(headers or {})
        if self.csrf:
            h["X-CSRF-Token"] = self.csrf
        if self.cookie:
            h["Cookie"] = self.cookie
        s, b, hd = http(method, BASE + path, body, h)
        sc = hd.get("Set-Cookie")
        if sc and sc.startswith("rw_session="):
            self.cookie = sc.split(";", 1)[0]
        return s, (json.loads(b) if b else None), hd


def mail_token(to, path):
    for _ in range(30):
        s, b, _ = http("GET", f"{MAILPIT}/api/v1/search?query=" + urllib.request.quote(f"to:{to}"))
        for m in json.loads(b).get("messages", []) if s == 200 else []:
            s2, body, _ = http("GET", f"{MAILPIT}/api/v1/message/{m['ID']}")
            text = json.loads(body).get("Text", "")
            found = re.search(re.escape(path) + r"\?token=([A-Za-z0-9_-]+)", text)
            if found:
                return found.group(1)
        time.sleep(0.5)
    return None


# ---- email verification and password reset over SMTP ------------------------------------------------------------
email = f"hard-{uuid.uuid4()}@example.org"
user = Client()
s, b, hd = user.call("POST", "/api/v1/auth/register",
                     {"email": email, "password": "correct horse battery staple", "displayName": "hard"})
check("register 201 with a trace id", s == 201 and re.fullmatch(r"[0-9a-f]{32}", hd.get("X-Trace-Id") or ""), str(s))
trace = hd.get("X-Trace-Id")
token = mail_token(email, "/verify-email")
check("verification email delivered through SMTP", bool(token))
s, b, _ = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
user.csrf = b["csrfToken"]
s, me, _ = user.call("GET", "/api/v1/auth/me")
check("unverified until the link is opened", me["emailVerified"] is False)
s, _, _ = http("POST", BASE + "/api/v1/auth/verify-email", {"token": token})
s2, me, _ = user.call("GET", "/api/v1/auth/me")
check("link confirms the address", s == 204 and me["emailVerified"] is True, str(s))
check("register audited with the request's trace id",
      psql(f"SELECT trace_id FROM audit_log WHERE action='auth.register' AND actor_id='{me['id']}';") == trace)

s, _, _ = http("POST", BASE + "/api/v1/auth/password-reset", {"email": email})
reset = mail_token(email, "/reset-password")
s, _, _ = http("POST", BASE + "/api/v1/auth/password-reset/confirm",
               {"token": reset, "newPassword": "another long passphrase"})
check("password reset 204", s == 204 and bool(reset), str(s))
s, _, _ = user.call("GET", "/api/v1/auth/me")
check("the old session ended", s == 401, str(s))
user = Client()
s, b, _ = user.call("POST", "/api/v1/auth/login", {"email": email, "password": "another long passphrase"})
check("sign-in with the new password", s == 200, str(s))
user.csrf = b["csrfToken"]

# ---- trace id through the queue to the worker --------------------------------------------------------------------
s, project, _ = user.call("POST", "/api/v1/projects", {"name": "Hardening", "researchTopic": "rice blast"})
pid = project["id"]
s, conv, _ = user.call("POST", f"/api/v1/projects/{pid}/conversations", {"agentId": "research-discovery", "title": "t"})
tp_trace = uuid.uuid4().hex
s, run, _ = user.call("POST", f"/api/v1/projects/{pid}/executions",
                      {"agentId": "research-discovery", "conversationId": conv["id"],
                       "input": {"query": "rice blast irrigation", "max_results": 2}},
                      {"Idempotency-Key": str(uuid.uuid4()), "traceparent": f"00-{tp_trace}-00f067aa0ba902b7-01"})
eid = run["executionId"]
for _ in range(90):
    s, view, _ = user.call("GET", f"/api/v1/executions/{eid}")
    if view["status"] in ("COMPLETED", "FAILED", "CANCELLED"):
        break
    time.sleep(1)
check("run completed", view["status"] == "COMPLETED", view["status"])
payload = psql(f"SELECT payload->>'traceparent' FROM outbox_events WHERE aggregate_id='{eid}' ORDER BY id LIMIT 1;")
check("the command carries the request's trace", tp_trace in payload, payload)
if WORKER_LOG:
    lines = [ln for ln in Path(WORKER_LOG).read_text().splitlines() if eid in ln]
    check("worker log lines carry the trace and the run", any(f"traceId={tp_trace}" in ln for ln in lines),
          lines[-1][:200] if lines else "no lines")

# ---- health, fault injection, metrics, headers --------------------------------------------------------------------
s, b, _ = http("GET", BASE + "/actuator/health/readiness")
check("readiness UP", s == 200, str(s))
subprocess.run(["docker", "pause", "rw-redis-1"], check=True, capture_output=True)
try:
    time.sleep(1)
    s_ready, _, _ = http("GET", BASE + "/actuator/health/readiness")
    s_live, _, _ = http("GET", BASE + "/actuator/health/liveness")
finally:
    subprocess.run(["docker", "unpause", "rw-redis-1"], check=True, capture_output=True)
check("Redis paused: readiness DOWN, liveness still UP (no restart loop)", s_ready == 503 and s_live == 200,
      f"{s_ready} {s_live}")
for _ in range(20):
    if http("GET", BASE + "/actuator/health/readiness")[0] == 200:
        break
    time.sleep(0.5)
check("readiness back after Redis returns", http("GET", BASE + "/actuator/health/readiness")[0] == 200)
s, b, _ = http("GET", BASE + "/actuator/prometheus")
check("Prometheus metrics", s == 200 and b"http_server_requests_seconds_bucket" in b, str(s))
s, _, hd = user.call("GET", "/api/v1/projects")
check("API security headers", "default-src 'none'" in (hd.get("Content-Security-Policy") or "")
      and hd.get("X-Content-Type-Options") == "nosniff" and hd.get("Referrer-Policy") == "no-referrer")

# ---- trusted forwarded headers (A8): the client address comes from X-Forwarded-For -----------------------------
ip = f"203.0.113.{uuid.uuid4().int % 200 + 1}"
codes = [http("POST", BASE + "/api/v1/auth/login", {"email": f"x{i}@example.org", "password": "wrong password!!"},
              {"X-Forwarded-For": ip})[0] for i in range(31)]
other = http("POST", BASE + "/api/v1/auth/login", {"email": "y@example.org", "password": "wrong password!!"},
             {"X-Forwarded-For": "198.51.100.7"})[0]
check("per-IP login limit keyed by the forwarded client address", codes[-1] == 429 and other == 401,
      f"{codes[-1]} {other}")

print("\nALL PASSED" if not failures else f"\n{len(failures)} FAILED: {failures}")
sys.exit(1 if failures else 0)
