"""LangGraph checkpoints in PostgreSQL (blueprint ADR-003, Ch.11.8, Ch.13.3 "Checkpointing and resumption").

The runtime's only direct database access (Ch.6.1, Ch.7.3 rule 4): schema ``agent_rt`` under the ``rw_runtime``
role created by migration V3, which cannot read business tables. Checkpoints are disposable execution state, never
the business record: PostgreSQL rows written by the Core are.
"""
import asyncio
import logging
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from langgraph.checkpoint.postgres.aio import AsyncPostgresSaver
from psycopg.rows import dict_row
from psycopg_pool import AsyncConnectionPool

CHECKPOINT_SCHEMA = "agent_rt"
log = logging.getLogger(__name__)


@asynccontextmanager
async def postgres_checkpointer(database_url: str, max_size: int = 10) -> AsyncIterator[AsyncPostgresSaver]:
    """Opens a pool as the runtime role, creates the checkpoint tables if missing, and yields the saver."""
    pool = AsyncConnectionPool(
        database_url, min_size=1, max_size=max_size, open=False,
        # The saver needs autocommit and dict rows; prepare_threshold=0 keeps it safe behind poolers.
        kwargs={"autocommit": True, "prepare_threshold": 0, "row_factory": dict_row,
                "options": f"-c search_path={CHECKPOINT_SCHEMA}"})
    await pool.open(wait=True)
    try:
        saver = AsyncPostgresSaver(pool)
        await saver.setup()
        yield saver
    finally:
        await pool.close()


async def expired_threads(saver: AsyncPostgresSaver, older_than_days: int, limit: int = 500) -> list[str]:
    """Executions whose newest checkpoint is older than ``older_than_days`` (from the checkpoint's own timestamp)."""
    async with saver.conn.connection() as conn:
        cur = await conn.execute(
            "SELECT thread_id FROM checkpoints GROUP BY thread_id "
            "HAVING max((checkpoint->>'ts')::timestamptz) < now() - make_interval(days => %s) LIMIT %s",
            (older_than_days, limit))
        return [row["thread_id"] for row in await cur.fetchall()]


async def delete_expired(saver: AsyncPostgresSaver, older_than_days: int) -> int:
    """Retention (Ch.17.8 "checkpoints 30 days after a terminal state", A20, D98). A run is terminal at most 7 days
    after its last checkpoint (the longest wait for a user), so threads untouched for ``older_than_days`` (default
    37) have been terminal for at least 30 days. A purged project's checkpoints go the same way. Returns the number
    of executions whose checkpoints were deleted."""
    deleted = 0
    while threads := await expired_threads(saver, older_than_days):
        for thread_id in threads:
            await delete_checkpoints(saver, thread_id)
        deleted += len(threads)
    return deleted


async def retention_loop(saver: AsyncPostgresSaver, older_than_days: int, interval_s: float,
                         stop: asyncio.Event) -> None:
    """Runs :func:`delete_expired` every ``interval_s`` until ``stop`` (agent worker)."""
    while not stop.is_set():
        try:
            n = await delete_expired(saver, older_than_days)
            if n:
                log.info("checkpoint retention removed %d execution(s)", n)
        except Exception:
            log.exception("checkpoint retention failed")
        try:
            await asyncio.wait_for(stop.wait(), timeout=interval_s)
        except TimeoutError:
            pass


async def delete_checkpoints(saver: AsyncPostgresSaver, execution_id: str) -> None:
    """Removes one execution's checkpoints (retention: 30 days after a terminal state, Ch.17.8)."""
    await saver.adelete_thread(execution_id)
