"""Container health probes (Ch.26.3). Exit 0 when healthy, 1 otherwise; prints one line.

    python -m agent_runtime.healthcheck worker      # agent worker: heartbeat key in Redis, consumer group joined
    python -m agent_runtime.healthcheck ingestion   # ingestion worker: the same on the ingestion stream
    python -m agent_runtime.healthcheck api         # runtime API: /internal/v1/health/live answers

Workers are checked through Redis, not their own process, so a worker stuck in a loop that no longer renews its
heartbeat is reported unhealthy. External providers are never checked (no restart loops when they are down).
"""
import asyncio
import sys

import httpx
from redis.asyncio import Redis

from agent_runtime.queue.commands import healthy
from agent_runtime.settings import get_settings


async def _worker(stream: str, group: str) -> tuple[bool, str]:
    redis = Redis.from_url(get_settings().redis_url)
    try:
        return await healthy(redis, stream, group)
    finally:
        await redis.aclose()


def main(argv: list[str]) -> int:
    kind = argv[0] if argv else "worker"
    s = get_settings()
    try:
        if kind == "api":
            r = httpx.get("http://127.0.0.1:8000/internal/v1/health/live", timeout=3)
            ok, msg = r.status_code == 200, f"HTTP {r.status_code}"
        elif kind == "ingestion":
            ok, msg = asyncio.run(_worker(s.ingest_stream, s.ingest_group))
        else:
            ok, msg = asyncio.run(_worker(s.command_stream, s.command_group))
    except Exception as e:
        ok, msg = False, f"{type(e).__name__}: {e}"
    print(("healthy: " if ok else "unhealthy: ") + msg)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
