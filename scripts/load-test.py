#!/usr/bin/env python3
# Load and abuse test (blueprint Ch.25.2 "cost exhaustion: load and abuse tests", Ch.29, Ch.30.6 "sizing hypotheses
# to be load tested"). Runs against a stack with LLM_PROVIDER=fake, so it measures the platform, not a model.
#   cd backend/agent-runtime && uv run python ../../scripts/load-test.py [base-url] [--users 8] [--minutes 2]
# More than 9 users from one address needs the registration counter cleared first (docs/runbooks/debugging.md).
# Each virtual user signs in once, then loops: list projects, read the project, ask for recommendations, start a
# Research Discovery run (when allowed) and follow it to the end. Reported: p50/p95/max per route, error counts,
# run throughput. Abuse checks at the end: limits answer 429 with Retry-After, never 5xx.
import argparse
import json
import statistics
import threading
import time
import urllib.error
import urllib.request
import uuid
from collections import defaultdict

p = argparse.ArgumentParser()
p.add_argument("base", nargs="?", default="http://localhost:8080")
p.add_argument("--users", type=int, default=8)   # registrations: 10 per IP per hour (one more for the burst)
p.add_argument("--minutes", type=float, default=2.0)
p.add_argument("--json")
args = p.parse_args()
BASE = args.base
lat = defaultdict(list)
status = defaultdict(lambda: defaultdict(int))
runs = {"started": 0, "completed": 0, "refused": 0}
lock = threading.Lock()


class Client:
    def __init__(self):
        self.cookie = self.csrf = None

    def call(self, route, method, path, body=None, headers=None):
        h = {"Content-Type": "application/json", **(headers or {})}
        if self.csrf:
            h["X-CSRF-Token"] = self.csrf
        if self.cookie:
            h["Cookie"] = self.cookie
        req = urllib.request.Request(BASE + path, None if body is None else json.dumps(body).encode(), h,
                                     method=method)
        t = time.perf_counter()
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                code, b, sc, hdrs = r.status, r.read(), r.headers.get("Set-Cookie"), r.headers
        except urllib.error.HTTPError as e:
            code, b, sc, hdrs = e.code, e.read(), e.headers.get("Set-Cookie"), e.headers
        except Exception:
            code, b, sc, hdrs = 0, b"", None, {}
        ms = (time.perf_counter() - t) * 1000
        with lock:
            lat[route].append(ms)
            status[route][code] += 1
        if sc and sc.startswith("rw_session="):
            self.cookie = sc.split(";", 1)[0]
        try:
            return code, (json.loads(b) if b else None), hdrs
        except ValueError:
            return code, None, hdrs


def signed_in(label):
    c = Client()
    email = f"load-{label}-{uuid.uuid4()}@example.org"
    c.call("register", "POST", "/api/v1/auth/register",
           {"email": email, "password": "correct horse battery staple", "displayName": label})
    s, b, _ = c.call("login", "POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
    if s != 200:
        raise SystemExit(f"login failed: {s} {b}")
    c.csrf = b["csrfToken"]
    return c


def user_loop(i, deadline):
    c = signed_in(f"u{i}")
    s, project, _ = c.call("create project", "POST", "/api/v1/projects",
                           {"name": f"Load {i}", "researchTopic": "rice blast irrigation"})
    pid = project["id"]
    _, conv, _ = c.call("create conversation", "POST", f"/api/v1/projects/{pid}/conversations",
                        {"agentId": "research-discovery", "title": "Load"})
    n = 0
    while time.time() < deadline:
        n += 1
        c.call("list projects", "GET", "/api/v1/projects")
        c.call("get project", "GET", f"/api/v1/projects/{pid}")
        if n % 3 == 1:
            c.call("recommend", "POST", f"/api/v1/projects/{pid}/recommendations",
                   {"requestText": "Find recent papers on rice blast and irrigation."})
        s, run, _ = c.call("start run", "POST", f"/api/v1/projects/{pid}/executions",
                           {"agentId": "research-discovery", "conversationId": conv["id"],
                            "input": {"query": "rice blast irrigation", "max_results": 3}},
                           {"Idempotency-Key": str(uuid.uuid4())})
        if s != 202:
            with lock:
                runs["refused"] += 1
            time.sleep(1)
            continue
        with lock:
            runs["started"] += 1
        for _ in range(120):
            s, view, _ = c.call("poll run", "GET", f"/api/v1/executions/{run['executionId']}")
            if view and view.get("status") in ("COMPLETED", "FAILED", "CANCELLED"):
                if view["status"] == "COMPLETED":
                    with lock:
                        runs["completed"] += 1
                break
            time.sleep(1)


def pct(values, q):
    values = sorted(values)
    return values[min(len(values) - 1, int(round(q * (len(values) - 1))))]


start = time.time()
deadline = start + args.minutes * 60
threads = [threading.Thread(target=user_loop, args=(i, deadline), daemon=True) for i in range(args.users)]
for t in threads:
    t.start()
for t in threads:
    t.join(timeout=args.minutes * 60 + 180)
elapsed = time.time() - start

# Abuse: a burst of failed logins for one account and a burst of recommendations answer 429, never 5xx.
abuse = Client()
codes = [abuse.call("abuse login", "POST", "/api/v1/auth/login",
                    {"email": "nobody@example.org", "password": "wrong password here"})[0] for _ in range(8)]
burst = signed_in("burst")
_, proj, _ = burst.call("create project", "POST", "/api/v1/projects", {"name": "Burst", "researchTopic": "x"})
rec_codes, retry_after = [], None
for _ in range(35):
    s, _, h = burst.call("abuse recommend", "POST", f"/api/v1/projects/{proj['id']}/recommendations",
                         {"requestText": "Summarise the key findings of my papers."})
    rec_codes.append(s)
    retry_after = retry_after or (h.get("Retry-After") if s == 429 else None)

report = {"users": args.users, "seconds": round(elapsed), "runs": runs,
          "runs_per_minute": round(runs["completed"] / (elapsed / 60), 1),
          "routes": {r: {"n": len(v), "p50_ms": round(statistics.median(v)), "p95_ms": round(pct(v, 0.95)),
                         "max_ms": round(max(v)), "status": dict(status[r])} for r, v in sorted(lat.items())},
          "abuse": {"failed_logins": codes, "recommendation_burst_429": rec_codes.count(429),
                    "retry_after": retry_after, "any_5xx": any(c >= 500 for c in codes + rec_codes)}}
print(json.dumps(report, indent=2))
if args.json:
    open(args.json, "w").write(json.dumps(report, indent=2))
errors = sum(n for r in status.values() for c, n in r.items() if c >= 500 or c == 0)
ok = errors == 0 and 429 in codes and report["abuse"]["recommendation_burst_429"] > 0 and not report["abuse"]["any_5xx"]
print("LOAD TEST OK" if ok else f"LOAD TEST FAILED ({errors} server errors or missing 429)")
raise SystemExit(0 if ok else 1)
