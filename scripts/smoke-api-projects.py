#!/usr/bin/env python3
# Smoke test against a running API: two-user isolation on every project route, versioning, pagination,
# archive and delete. Usage: scripts/smoke-api-projects.py [http://localhost:8080]
# Each run registers 2 users; the default limit is 10 registrations per IP per hour (rw.auth.limits).
"""Live two-user isolation check for U03 against a running API (stdlib only)."""
import json, sys, urllib.error, urllib.request, uuid

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080"
failures = []


class Client:
    def __init__(self):
        self.cookie = None  # handled by hand: the stdlib jar refuses Secure cookies on http://localhost
        self.csrf = None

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
                return r.status, (json.loads(raw) if raw else None), dict(r.headers)
        except urllib.error.HTTPError as e:
            raw = e.read()
            return e.code, (json.loads(raw) if raw else None), dict(e.headers)

    def signup(self, label):
        email = f"{label}-{uuid.uuid4()}@example.org"
        s, b, _ = self.call("POST", "/api/v1/auth/register",
                            {"email": email, "password": "correct horse battery staple", "displayName": label})
        assert s == 201, (s, b)
        self.id = b["id"]
        s, b, _ = self.call("POST", "/api/v1/auth/login", {"email": email, "password": "correct horse battery staple"})
        assert s == 200, (s, b)
        self.csrf = b["csrfToken"]
        return self


def expect(label, got, want, body=None, code=None):
    ok = got == want and (code is None or (body or {}).get("code") == code)
    print(f"{'PASS' if ok else 'FAIL'}  {label}: {got}" + (f" {body.get('code')}" if body and 'code' in body else ""))
    if not ok:
        failures.append(label)


owner = Client().signup("owner")
outsider = Client().signup("outsider")
s, p, h = owner.call("POST", "/api/v1/projects", {"name": "Victim project", "researchTopic": "rice"})
expect("create project", s, 201)
expect("create sets ETag", h.get("ETag"), '"0"')
pid = p["id"]
s, n, _ = owner.call("POST", f"/api/v1/projects/{pid}/notes", {"title": "Secret", "body": "canary-7f3a"})
expect("create note", s, 201)
nid = n["noteId"]

routes = [
    ("GET", f"/api/v1/projects/{pid}", None),
    ("PATCH", f"/api/v1/projects/{pid}", {"name": "stolen"}),
    ("POST", f"/api/v1/projects/{pid}/archive", None),
    ("POST", f"/api/v1/projects/{pid}/unarchive", None),
    ("DELETE", f"/api/v1/projects/{pid}", {"confirmName": "Victim project"}),
    ("POST", f"/api/v1/projects/{pid}/notes", {"title": "x", "body": "y"}),
    ("GET", f"/api/v1/projects/{pid}/notes", None),
    ("GET", f"/api/v1/projects/{pid}/notes/{nid}", None),
    ("PATCH", f"/api/v1/projects/{pid}/notes/{nid}", {"title": "stolen"}),
    ("DELETE", f"/api/v1/projects/{pid}/notes/{nid}", None),
]
for m, path, body in routes:
    s, b, _ = outsider.call(m, path, body)  # no If-Match: the guard must answer 404 before any 428
    expect(f"outsider {m} {path.replace(pid, '{p}').replace(nid, '{n}')}", s, 404, b, "NOT_FOUND")

s, b, _ = owner.call("GET", f"/api/v1/projects/{pid}")
expect("owner project untouched (name)", b["name"], "Victim project")
expect("owner project untouched (version)", b["version"], 0)
s, b, _ = owner.call("GET", f"/api/v1/projects/{pid}/notes/{nid}")
expect("owner note untouched", b["title"], "Secret")
s, b, _ = outsider.call("GET", "/api/v1/projects")
expect("outsider list hides project", pid in json.dumps(b) or "canary" in json.dumps(b), False)

s, b, _ = owner.call("PATCH", f"/api/v1/projects/{pid}", {"researchTopic": "field images"})
expect("PATCH without If-Match", s, 428, b, "PRECONDITION_REQUIRED")
s, b, h = owner.call("PATCH", f"/api/v1/projects/{pid}", {"researchTopic": "field images"}, {"If-Match": '"0"'})
expect("PATCH with If-Match", s, 200)
expect("PATCH bumps ETag", h.get("ETag"), '"1"')
s, b, _ = owner.call("PATCH", f"/api/v1/projects/{pid}", {"name": "x"}, {"If-Match": '"0"'})
expect("stale If-Match", s, 412, b, "VERSION_CONFLICT")
s, b, _ = owner.call("GET", f"/api/v1/projects/{pid}")
expect("counts present", b.get("counts", {}).get("notes"), 1)

for i in range(3):
    owner.call("POST", "/api/v1/projects", {"name": f"Extra {i}"})
s, b, _ = owner.call("GET", "/api/v1/projects?limit=2")
expect("page 1 size", len(b["items"]), 2)
s, b2, _ = owner.call("GET", "/api/v1/projects?limit=2&cursor=" + b["nextCursor"])
expect("page 2 size", len(b2["items"]), 2)
expect("page 2 last", b2.get("nextCursor"), None)
expect("pages disjoint", {x["id"] for x in b["items"]} & {x["id"] for x in b2["items"]}, set())

s, b, _ = owner.call("POST", f"/api/v1/projects/{pid}/archive")
expect("archive", (s, b["status"]), (200, "ARCHIVED"))
s, b, _ = owner.call("POST", f"/api/v1/projects/{pid}/notes", {"title": "t", "body": "b"})
expect("note on archived", s, 409, b, "PROJECT_ARCHIVED")
s, b, _ = owner.call("GET", "/api/v1/projects?status=ARCHIVED")
expect("archived filter", [x["id"] for x in b["items"]], [pid])
s, b, _ = owner.call("POST", f"/api/v1/projects/{pid}/unarchive")
expect("unarchive", (s, b["status"]), (200, "ACTIVE"))

s, b, _ = owner.call("DELETE", f"/api/v1/projects/{pid}", {"confirmName": "victim project"})
expect("delete wrong name", s, 400, b, "CONFIRMATION_MISMATCH")
s, b, _ = owner.call("DELETE", f"/api/v1/projects/{pid}", {"confirmName": "Victim project"})
expect("delete", (s, b["status"]), (202, "PENDING_DELETION"))
s, b, _ = owner.call("GET", f"/api/v1/projects/{pid}")
expect("deleted is 404", s, 404, b, "NOT_FOUND")

print(f"\n{len(failures)} failure(s)")
sys.exit(1 if failures else 0)
