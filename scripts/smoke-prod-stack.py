#!/usr/bin/env python3
# Live check for the production-like stack (infra/compose.prod.yaml, docs/runbooks/deploy.md), everything reached
# through the proxy as a browser would, plus `docker compose exec` probes for the network layout.
#   docker compose --env-file .env.production -f infra/compose.prod.yaml --profile local up -d --build
#   cd backend/agent-runtime && uv run python ../../scripts/smoke-prod-stack.py [http://localhost:8088]
"""Security headers and CSP on pages; /internal, /actuator and /v3/api-docs not reachable from outside; registration
requires a verified address (login 403 EMAIL_NOT_VERIFIED, link from Mailpit, then login); an uploaded PDF reaches
READY through the internal presigned URLs; an agent run completes; the ingestion worker has no route to the internet
while the agent worker has; every process healthy."""
import hashlib
import json
import os
import re
import subprocess
import sys
import textwrap
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "backend" / "agent-runtime" / "tests"))
from pdfgen import build_pdf  # noqa: E402

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8088"
MAILPIT = os.environ.get("SMOKE_MAILPIT", "http://localhost:8025")
# SMOKE_ENV_FILE and SMOKE_COMPOSE_FILES (colon separated) select another layout, e.g. the Vercel backend:
#   SMOKE_COMPOSE_FILES=infra/compose.prod.yaml:infra/compose.vercel.yaml ... smoke-prod-stack.py http://localhost:3000
COMPOSE = ["docker", "compose", "--env-file", os.environ.get("SMOKE_ENV_FILE", str(ROOT / ".env.production"))]
for _f in os.environ.get("SMOKE_COMPOSE_FILES", "infra/compose.prod.yaml").split(":"):
    COMPOSE += ["-f", str(ROOT / _f)]
failures = []


def check(label, ok, detail=""):
    print(f"{'PASS' if ok else 'FAIL'}  {label}" + (f": {detail}" if detail else ""))
    if not ok:
        failures.append(label)


def http(method, url, body=None, headers=None, raw=False):
    data = body if raw else (None if body is None else json.dumps(body).encode())
    h = dict(headers or {}) if raw else {"Content-Type": "application/json", **(headers or {})}
    req = urllib.request.Request(url, data, h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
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
    for _ in range(40):
        s, b, _ = http("GET", f"{MAILPIT}/api/v1/search?query=" + urllib.request.quote(f"to:{to}"))
        for m in json.loads(b).get("messages", []) if s == 200 else []:
            _, body, _ = http("GET", f"{MAILPIT}/api/v1/message/{m['ID']}")
            found = re.search(re.escape(path) + r"\?token=([A-Za-z0-9_-]+)", json.loads(body).get("Text", ""))
            if found:
                return found.group(1)
        time.sleep(0.5)
    return None


def compose(*args):
    return subprocess.run(COMPOSE + list(args), text=True, capture_output=True)


# ---- edge: headers and private paths ------------------------------------------------------------------------------
s, _, hd = http("GET", BASE + "/login")
check("login page served by the web through the proxy", s == 200, str(s))
csp = hd.get("Content-Security-Policy") or ""
check("CSP set", "default-src 'self'" in csp and "frame-ancestors 'none'" in csp, csp[:80])
check("HSTS, nosniff, frame and referrer headers", all(hd.get(k) for k in (
    "Strict-Transport-Security", "X-Content-Type-Options", "X-Frame-Options", "Referrer-Policy")))
check("no Server header", hd.get("Server") is None, str(hd.get("Server")))
for path in ("/internal/v1/health", "/api/../internal/v1/admin/tool-manifests", "/actuator/health",
             "/actuator/prometheus", "/v3/api-docs", "/api/v3/api-docs"):
    s, _, _ = http("GET", BASE + path)
    check(f"{path} not reachable from outside", s in (404, 401, 403), str(s))

# ---- account: verification required -------------------------------------------------------------------------------
email = f"prod-{uuid.uuid4()}@example.org"
password = "correct horse battery staple"
user = Client()
s, b, hd = user.call("POST", "/api/v1/auth/register", {"email": email, "password": password, "displayName": "prod"})
check("register 201, verification required, trace id", s == 201 and b.get("verificationRequired") is True
      and re.fullmatch(r"[0-9a-f]{32}", hd.get("X-Trace-Id") or ""), f"{s} {b}")
s, b, _ = user.call("POST", "/api/v1/auth/login", {"email": email, "password": password})
check("login refused before verification", s == 403 and (b or {}).get("code") == "EMAIL_NOT_VERIFIED", f"{s} {b}")
token = mail_token(email, "/verify-email")
check("verification email delivered (SMTP to Mailpit)", bool(token))
s, _, _ = http("POST", BASE + "/api/v1/auth/verify-email", {"token": token})
check("link confirms the address", s == 204, str(s))
s, b, hd = user.call("POST", "/api/v1/auth/login", {"email": email, "password": password})
check("login after verification", s == 200, str(s))
user.csrf = b["csrfToken"]
check("session cookie is Secure and HttpOnly", "HttpOnly" in (hd.get("Set-Cookie") or "")
      and "Secure" in (hd.get("Set-Cookie") or ""), hd.get("Set-Cookie", "")[:120])

# ---- upload and ingestion through the internal presigned URLs ------------------------------------------------------
s, project, _ = user.call("POST", "/api/v1/projects", {"name": "Prod smoke", "researchTopic": "rice blast water"})
pid = project["id"]
lines = [(18, "Water regimes and rice blast"), (13, "Abstract")]
lines += [(10, ln) for ln in textwrap.wrap("We compared blast severity under two water regimes in twelve farmer "
                                           "fields; severity fell by 31% under alternate wetting and drying.", 95)]
data = build_pdf([lines], {"Title": "Water regimes and rice blast", "Author": "Smoke Test"})
s, reg, _ = user.call("POST", f"/api/v1/projects/{pid}/documents",
                      {"filename": "prod.pdf", "sizeBytes": len(data), "mimeType": "application/pdf",
                       "sha256": hashlib.sha256(data).hexdigest()})
s, _, _ = http("PUT", reg["upload"]["url"], data, {"Content-Type": "application/pdf"}, raw=True)
check("browser upload to the public storage URL", s == 200, str(s))
user.call("POST", f"/api/v1/projects/{pid}/documents/{reg['documentId']}/complete")
for _ in range(240):
    s, st, _ = user.call("GET", f"/api/v1/projects/{pid}/documents/{reg['documentId']}/status")
    if st["status"] in ("READY", "PARTIAL", "FAILED") and st.get("jobStatus") in ("SUCCEEDED", "FAILED"):
        break
    time.sleep(1)
check("document READY", st["status"] == "READY", json.dumps(st)[:200])

# ---- an agent run ----------------------------------------------------------------------------------------------------
s, conv, _ = user.call("POST", f"/api/v1/projects/{pid}/conversations", {"agentId": "research-discovery", "title": "x"})
s, run, _ = user.call("POST", f"/api/v1/projects/{pid}/executions",
                      {"agentId": "research-discovery", "conversationId": conv["id"],
                       "input": {"query": "rice blast irrigation", "max_results": 3}},
                      {"Idempotency-Key": str(uuid.uuid4())})
check("run accepted", s == 202, f"{s} {run}")
for _ in range(180):
    s, view, _ = user.call("GET", f"/api/v1/executions/{run['executionId']}")
    if view["status"] in ("COMPLETED", "FAILED", "CANCELLED"):
        break
    time.sleep(1)
check("agent run COMPLETED", view["status"] == "COMPLETED", f"{view['status']} {view.get('error')}")

# ---- web app on another host (Vercel layout, D102): limits per visitor, not per web server ------------------------
if os.environ.get("SMOKE_FORWARDED_IP_CHECK"):
    # The test plays the platform: it sets x-forwarded-for as Vercel does; the web app's proxy passes it with the
    # shared secret, the API counts sign-in failures per visitor.
    visitor = f"203.0.113.{uuid.uuid4().int % 200 + 1}"
    codes = [http("POST", BASE + "/api/v1/auth/login", {"email": f"x{i}@example.org", "password": "wrong password!!"},
                  {"X-Forwarded-For": visitor})[0] for i in range(31)]
    other = http("POST", BASE + "/api/v1/auth/login", {"email": "y@example.org", "password": "wrong password!!"},
                 {"X-Forwarded-For": "198.51.100.9"})[0]
    check("sign-in limit counted per visitor through the web app", codes[-1] == 429 and other == 401,
          f"{codes[-1]} {other}")
    forged = http("POST", BASE + "/api/v1/auth/login", {"email": "z@example.org", "password": "wrong password!!"},
                  {"X-Forwarded-For": "198.51.100.10", "X-RW-Client-IP": visitor, "X-RW-Proxy-Secret": "guess"})[0]
    check("a browser cannot pick its own counted address", forged == 401, str(forged))

# ---- network layout and health ---------------------------------------------------------------------------------------
PROBE = ("import socket,sys\ntry:\n socket.create_connection(('1.1.1.1',443),timeout=5); print('OPEN')\n"
         "except OSError as e:\n print('BLOCKED', e)")
r = compose("exec", "-T", "ingestion-worker", "python", "-c", PROBE)
if os.environ.get("SMOKE_PLATFORM_EGRESS"):
    # Platforms without egress control (Render, D103): reported, not checked; the parse sandbox is the only barrier.
    print(f"INFO  ingestion worker internet access (not restricted on this platform): {r.stdout.strip()}")
else:
    check("ingestion worker cannot reach the internet", r.stdout.startswith("BLOCKED"), (r.stdout + r.stderr).strip())
r = compose("exec", "-T", "agent-worker", "python", "-c", PROBE)
check("agent worker can (providers)", r.stdout.startswith("OPEN"), (r.stdout + r.stderr).strip())
r = compose("ps", "--format", "json")
rows = [json.loads(x) for x in r.stdout.splitlines() if x.strip()]
unhealthy = [x["Service"] for x in rows if x.get("Health") not in ("", "healthy")]
check("every container with a health check is healthy", not unhealthy and len(rows) >= 8,
      f"{len(rows)} containers, unhealthy: {unhealthy}")

print("\nALL PASSED" if not failures else f"\n{len(failures)} FAILED: {failures}")
sys.exit(1 if failures else 0)
