"""LangGraph checkpoints in PostgreSQL (blueprint ADR-003, Ch.11.8, Ch.13.3 "Checkpointing and resumption").

The runtime's only direct database access (Ch.6.1, Ch.7.3 rule 4): schema ``agent_rt`` under the ``rw_runtime``
role created by migration V3, which cannot read business tables. Checkpoints are disposable execution state, never
the business record: PostgreSQL rows written by the Core are.
"""
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from langgraph.checkpoint.postgres.aio import AsyncPostgresSaver
from psycopg.rows import dict_row
from psycopg_pool import AsyncConnectionPool

CHECKPOINT_SCHEMA = "agent_rt"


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


async def delete_checkpoints(saver: AsyncPostgresSaver, execution_id: str) -> None:
    """Removes one execution's checkpoints (retention: 30 days after a terminal state, Ch.17.8)."""
    await saver.adelete_thread(execution_id)
