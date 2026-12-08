"""Checkpoints in real PostgreSQL 18 under the least-privilege runtime role (needs Docker; skipped without it)."""
import asyncio
import time
from pathlib import Path

import psycopg
import pytest

from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.llm.gateway import LLMResponse, ToolCall
from agent_runtime.orchestrator.checkpoint import postgres_checkpointer
from agent_runtime.orchestrator.engine import ExecutionEngine
from agent_runtime.schemas.common import ExecutionSpec
from tests.scripted import record_reply
from tests.test_engine import CONFIG, FakeCore, Script, build, final

docker = pytest.importorskip("docker")
MIGRATIONS = Path(__file__).resolve().parents[3] / "db" / "migration"
RUNTIME_USER, RUNTIME_PASSWORD = "rw_runtime", "test-runtime-pw"


def _docker_available() -> bool:
    try:
        docker.from_env().ping()
        return True
    except Exception:
        return False


pytestmark = pytest.mark.skipif(not _docker_available(), reason="Docker is not available")


@pytest.fixture(scope="module")
def database():
    from testcontainers.community.postgres import PostgresContainer
    with PostgresContainer("pgvector/pgvector:0.8.7-pg18", username="rw", password="rw", dbname="rw",
                           driver=None) as pg:
        admin_url = pg.get_connection_url()
        with psycopg.connect(admin_url, autocommit=True) as conn:
            for name in ("V1__core_schema.sql", "V3__agent_runtime_checkpoints.sql"):
                sql = (MIGRATIONS / name).read_text()
                sql = sql.replace("${runtimeDbUser}", RUNTIME_USER).replace("${runtimeDbPassword}", RUNTIME_PASSWORD)
                conn.execute(sql)
        host, port = pg.get_container_host_ip(), pg.get_exposed_port(5432)
        yield {"admin": admin_url,
               "runtime": f"postgresql://{RUNTIME_USER}:{RUNTIME_PASSWORD}@{host}:{port}/rw"}


def _spec(execution_id: str) -> ExecutionSpec:
    _, spec = build(Script())
    return spec.model_copy(update={"execution_id": execution_id, "deadline_epoch_s": time.time() + 60})


def _engine(llm, saver) -> ExecutionEngine:
    engine, _ = build(llm)
    return ExecutionEngine(engine.agents, engine.tools, llm, FakeCore(), saver)


def test_runtime_role_cannot_touch_business_tables(database):
    with psycopg.connect(database["runtime"], autocommit=True) as conn:
        for statement in ("SELECT count(*) FROM public.users", "SELECT count(*) FROM public.agent_executions",
                          "INSERT INTO public.audit_log (actor_type, actor_id, action, target_type, target_id, outcome)"
                          " VALUES ('SYSTEM','x','x','x','x','ALLOWED')"):
            with pytest.raises(psycopg.errors.InsufficientPrivilege):
                conn.execute(statement)
        with pytest.raises(psycopg.errors.InsufficientPrivilege):
            conn.execute("CREATE TABLE public.sneaky (id int)")
        assert conn.execute("SHOW search_path").fetchone()[0] == "agent_rt"


def test_checkpoints_live_in_agent_rt_and_survive_a_new_pool(database):
    ask = LLMResponse(tool_calls=[ToolCall(call_id="1", name="ask_user", arguments={"question": "Which crop?"})])
    spec = _spec("exec-resume")

    async def first_worker():
        async with postgres_checkpointer(database["runtime"]) as saver:
            return await _engine(Script(ask), saver).run(spec)

    async def second_worker():  # a different process in production: new pool, new engine, same execution id
        async with postgres_checkpointer(database["runtime"]) as saver:
            return await _engine(Script(final("reached 91.2 percent accuracy on the held-out")), saver).run(
                spec, user_answer="rice")

    assert asyncio.run(first_worker())["status"] == "WAITING_FOR_USER"
    out = asyncio.run(second_worker())
    assert out["status"] == "COMPLETED"
    assert out["output"]["claims"][0]["finding_type"] == "SUPPORTED"

    with psycopg.connect(database["admin"], autocommit=True) as conn:
        tables = {r[0] for r in conn.execute(
            "SELECT table_name FROM information_schema.tables WHERE table_schema = 'agent_rt'")}
        assert {"checkpoints", "checkpoint_writes", "checkpoint_blobs"} <= tables
        threads = conn.execute("SELECT count(DISTINCT thread_id) FROM agent_rt.checkpoints "
                               "WHERE thread_id = 'exec-resume'").fetchone()[0]
        assert threads == 1
        assert conn.execute("SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public' "
                            "AND table_name LIKE 'checkpoint%'").fetchone()[0] == 0


def test_transient_failure_retries_from_the_last_checkpoint(database):
    calls = {"n": 0}

    class Flaky(Script):
        async def complete(self, **kw):
            if (reply := record_reply(kw)) is not None:
                return reply
            calls["n"] += 1
            item = self.replies.pop(0)
            if isinstance(item, Exception):
                raise item
            return item

    spec = _spec("exec-retry")
    llm = Flaky(AgentError(ErrorClass.TRANSIENT, "LLM_429", "slow down"),
                final("reached 91.2 percent accuracy on the held-out"))

    async def flow():
        async with postgres_checkpointer(database["runtime"]) as saver:
            with pytest.raises(AgentError):
                await _engine(llm, saver).run(spec)
        async with postgres_checkpointer(database["runtime"]) as saver:  # the retry attempt, new pool
            return await _engine(llm, saver).run(spec)

    assert asyncio.run(flow())["status"] == "COMPLETED"
    assert calls["n"] == 2  # retrieval was not repeated; only the failed model node re-ran
    assert CONFIG.id == "literature-review"


def test_resumed_execution_copies_the_failed_runs_thread(database):
    """Workflow G in PostgreSQL: the worker copies the failed execution's thread (acopy_thread) into the new one."""
    from agent_runtime.core.client import Claim
    from agent_runtime.orchestrator.worker import Worker
    from tests.test_worker import FakeClient, FakeQueue, command
    from tests.test_worker import Script as WorkerScript
    from tests.test_worker import spec as worker_spec

    llm = WorkerScript(AgentError(ErrorClass.TRANSIENT, "LLM_5XX", "down"),
                       final("reached 91.2 percent accuracy on the held-out"))
    client = FakeClient(Claim(worker_spec("pg-src"), "grant", None, None),
                        Claim(worker_spec("pg-dst"), "grant", None, "pg-src"))

    async def flow():
        async with postgres_checkpointer(database["runtime"]) as saver:
            engine, _ = build(Script())
            w = Worker(FakeQueue(), client, engine.agents, engine.tools, llm, saver, "w1")
            await w.handle(command("pg-src"))
            await w.handle(command("pg-dst"))

    asyncio.run(flow())
    assert [r["status"] for r in client.results] == ["FAILED", "COMPLETED"]
    assert client.searches == 2   # one retrieval plan (d1: dimensions + tables), not repeated
    with psycopg.connect(database["admin"], autocommit=True) as conn:
        assert conn.execute("SELECT count(*) FROM agent_rt.checkpoints WHERE thread_id = 'pg-src'").fetchone()[0] > 0


def test_retention_deletes_only_threads_untouched_for_the_retention_period(database):
    """A20 / D98: checkpoints of executions whose newest checkpoint is older than the retention are deleted."""
    from agent_runtime.orchestrator.checkpoint import delete_expired

    ask = LLMResponse(tool_calls=[ToolCall(call_id="1", name="ask_user", arguments={"question": "Which crop?"})])

    async def make(execution_id):
        async with postgres_checkpointer(database["runtime"]) as saver:
            await _engine(Script(ask), saver).run(_spec(execution_id))

    asyncio.run(make("exec-old"))
    asyncio.run(make("exec-fresh"))
    with psycopg.connect(database["admin"], autocommit=True) as conn:
        conn.execute("UPDATE agent_rt.checkpoints SET checkpoint = jsonb_set(checkpoint, '{ts}', "
                     "to_jsonb((now() - interval '40 days')::text)) WHERE thread_id = 'exec-old'")

    async def prune():
        async with postgres_checkpointer(database["runtime"]) as saver:
            return await delete_expired(saver, 37)

    assert asyncio.run(prune()) == 1
    with psycopg.connect(database["admin"], autocommit=True) as conn:
        left = {r[0] for r in conn.execute("SELECT DISTINCT thread_id FROM agent_rt.checkpoints")}
    assert "exec-old" not in left and "exec-fresh" in left
