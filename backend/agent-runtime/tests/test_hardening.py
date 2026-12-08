"""U21 (Ch.26.1-26.3, Ch.19.8, Ch.25.1): retries and circuit breakers, log context and JSON logs, trace propagation,
parse network isolation modes, readiness."""
import asyncio
import json
import logging

import httpx
import pytest

from agent_runtime import observability as obs
from agent_runtime.ingestion import sandbox
from agent_runtime.resilience import CircuitBreaker, CircuitOpen, breaker, get_with_retry
from agent_runtime.scholarly.base import ScholarlyUnavailable
from agent_runtime.scholarly.live import LiveScholarly


def run(c):
    return asyncio.run(c)


def http(handler):
    return httpx.AsyncClient(transport=httpx.MockTransport(handler))


async def no_sleep(_s):
    return None


# ---- retries (Ch.26.2 "two in-call retries with jitter on 429 and 5xx") -------------------------------------------

def test_two_retries_on_5xx_then_success():
    calls = []

    def handler(request):
        calls.append(1)
        return httpx.Response(503) if len(calls) < 3 else httpx.Response(200, json={"ok": True})

    r = run(get_with_retry(http(handler), "https://x/y", sleep=no_sleep))
    assert r.status_code == 200 and len(calls) == 3


def test_retry_after_is_honoured_and_capped():
    delays = []

    async def sleep(s):
        delays.append(s)

    r = run(get_with_retry(http(lambda req: httpx.Response(429, headers={"Retry-After": "120"})), "https://x",
                           sleep=sleep, max_delay_s=2.0))
    assert r.status_code == 429 and delays == [2.0, 2.0]


def test_4xx_is_not_retried_and_network_errors_are_raised_after_retries():
    calls = []

    def not_found(request):
        calls.append(1)
        return httpx.Response(404)

    assert run(get_with_retry(http(not_found), "https://x", sleep=no_sleep)).status_code == 404
    assert len(calls) == 1

    def down(request):
        calls.append(1)
        raise httpx.ConnectError("refused")

    with pytest.raises(httpx.ConnectError):
        run(get_with_retry(http(down), "https://x", sleep=no_sleep))
    assert len(calls) == 4


# ---- circuit breakers (Ch.26.2 "per provider; open on sustained failure; fail fast") ------------------------------

def test_breaker_opens_after_consecutive_failures_and_lets_one_trial_through():
    now = [0.0]
    b = CircuitBreaker("p", failures=3, reset_s=30, clock=lambda: now[0])
    for _ in range(2):
        b.before()
        b.failure()
    assert b.state == "closed"
    b.before()
    b.failure()
    assert b.state == "open"
    with pytest.raises(CircuitOpen, match="p is unavailable"):
        b.before()
    now[0] = 31
    b.before()                       # the trial call
    with pytest.raises(CircuitOpen):
        b.before()                   # only one trial at a time
    b.failure()                      # trial failed: open again
    assert b.state == "open"
    now[0] = 62
    b.before()
    b.success()
    assert b.state == "closed" and b.consecutive == 0


def test_a_provider_that_keeps_failing_fails_fast_as_unavailable():
    calls = []

    def down(request):
        calls.append(1)
        return httpx.Response(502)

    async def flow():
        s = LiveScholarly(http=http(down))
        for _ in range(5):
            with pytest.raises(ScholarlyUnavailable):
                await s._get("https://api.crossref.org/works/x", None, "crossref", 50)
        before = len(calls)
        with pytest.raises(ScholarlyUnavailable, match="unavailable after repeated failures"):
            await s._get("https://api.crossref.org/works/x", None, "crossref", 50)
        return before

    import agent_runtime.resilience as res
    original = res.asyncio.sleep
    res.asyncio.sleep = no_sleep
    try:
        before = run(flow())
    finally:
        res.asyncio.sleep = original
    assert before == 15              # 5 calls x (1 + 2 retries)
    assert len(calls) == before      # the open circuit sent nothing
    assert breaker("scholarly:crossref").state == "open"
    assert breaker("scholarly:openalex").state == "closed"   # per provider


# ---- log context and JSON logs (Ch.26.1, Ch.19.8) -------------------------------------------------------------------

def test_run_context_is_per_task_and_reaches_json_logs(caplog):
    records = []

    class Keep(logging.Handler):
        def emit(self, record):
            records.append(json.loads(obs.JsonFormatter().format(record)))

    handler = Keep()
    handler.addFilter(obs.ContextFilter())
    log = logging.getLogger("test.hardening")
    log.addHandler(handler)
    log.setLevel(logging.INFO)

    async def one(execution_id, traceparent):
        obs.continue_trace(traceparent)
        obs.bind(executionId=execution_id, attemptNo=1)
        await asyncio.sleep(0)
        log.info("step")
        return obs.outgoing_traceparent()

    async def both():
        return await asyncio.gather(
            asyncio.create_task(one("e1", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")),
            asyncio.create_task(one("e2", None)))

    try:
        out1, out2 = run(both())
    finally:
        log.removeHandler(handler)
    by_exec = {r["executionId"]: r for r in records}
    assert by_exec["e1"]["traceId"] == "4bf92f3577b34da6a3ce929d0e0e4736"
    assert by_exec["e2"]["traceId"] != by_exec["e1"]["traceId"] and len(by_exec["e2"]["traceId"]) == 32
    assert by_exec["e1"]["attemptNo"] == "1" and by_exec["e1"]["level"] == "INFO"
    assert by_exec["e1"]["@timestamp"].endswith("Z")
    assert out1.startswith("00-4bf92f3577b34da6a3ce929d0e0e4736-") and not out1.endswith("00f067aa0ba902b7-01")
    assert obs.current() == {}       # nothing leaked into the caller's context
    assert out2 and out2 != out1


def test_core_calls_carry_the_runs_traceparent():
    from tests.test_core_client import client

    seen = {}

    def handler(request):
        seen["tp"] = request.headers.get("traceparent")
        return httpx.Response(409)

    async def flow():
        with obs.bound(traceId="4bf92f3577b34da6a3ce929d0e0e4736"):
            return await client(handler).claim("e1", "w1")

    assert run(flow()) is None
    assert seen["tp"].startswith("00-4bf92f3577b34da6a3ce929d0e0e4736-")


def test_text_logs_show_the_context_tags():
    record = logging.LogRecord("x", logging.INFO, __file__, 1, "hello", None, None)
    record.rw = {"traceId": "t" * 32, "executionId": "e1"}
    assert obs.TextFormatter().format(record).endswith(f"hello [traceId={'t' * 32} executionId=e1]")


# ---- parse sandbox network isolation (Ch.25.1, D101) ----------------------------------------------------------------

@pytest.fixture
def isolation():
    yield sandbox._isolation
    sandbox.configure("auto")


def test_namespace_prefix_when_available(isolation, monkeypatch):
    sandbox.configure("auto")
    monkeypatch.setitem(isolation, "available", True)
    assert sandbox.isolation_prefix() == ["unshare", "--user", "--net", "--map-root-user"]
    assert sandbox.isolation_in_effect() == "namespace"
    sandbox.configure("none")
    assert sandbox.isolation_prefix() == []


def test_required_namespace_refuses_to_parse_without_it(isolation, monkeypatch):
    sandbox.configure("namespace")
    monkeypatch.setitem(isolation, "available", False)
    with pytest.raises(sandbox.SandboxError, match="network isolation was required"):
        sandbox.isolation_prefix()
    sandbox.configure("auto")
    monkeypatch.setitem(isolation, "available", False)
    assert sandbox.isolation_prefix() == [] and sandbox.isolation_in_effect() == "environment only"


def test_the_child_runs_under_the_prefix(isolation, monkeypatch, tmp_path):
    seen = {}

    async def fake_exec(*args, **kwargs):
        seen["args"] = args
        raise RuntimeError("stop here")

    monkeypatch.setattr(sandbox.asyncio, "create_subprocess_exec", fake_exec)
    sandbox.configure("auto")
    monkeypatch.setitem(isolation, "available", True)
    with pytest.raises(RuntimeError):
        run(sandbox.run("inspect", "pypdf", str(tmp_path / "x.pdf"), 5))
    assert seen["args"][:4] == ("unshare", "--user", "--net", "--map-root-user")
    assert seen["args"][5:7] == ("-m", "agent_runtime.ingestion.sandbox")


def test_isolation_mode_is_validated():
    with pytest.raises(ValueError):
        sandbox.configure("firewall")


# ---- readiness (Ch.26.3) --------------------------------------------------------------------------------------------

def test_runtime_readiness_waits_for_the_embedding_model():
    from fastapi.testclient import TestClient

    from agent_runtime.api.app import create_app
    from agent_runtime.embeddings.base import CachingEmbedder
    from agent_runtime.embeddings.fake import FakeEmbedder

    class Slow(FakeEmbedder):
        loaded = False

        @property
        def ready(self):
            return self.loaded

    inner = Slow()
    app = create_app(embedder=CachingEmbedder(inner))
    with TestClient(app) as c:
        inner.loaded = False
        r = c.get("/internal/v1/health/ready")
        assert r.status_code == 503 and r.json()["embeddingReady"] is False
        assert c.get("/internal/v1/health/live").status_code == 200   # liveness never depends on it
        inner.loaded = True
        r = c.get("/internal/v1/health/ready")
        assert r.status_code == 200 and r.json()["status"] == "UP"
