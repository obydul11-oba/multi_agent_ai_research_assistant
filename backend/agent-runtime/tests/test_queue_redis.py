"""The command stream in real Redis (Ch.19.1-19.3, Ch.19.7): group, read, ack, takeover, dead letter, cancel flag."""
import asyncio

import pytest

from agent_runtime.queue.commands import CommandQueue

docker = pytest.importorskip("docker")


def _docker_available() -> bool:
    try:
        docker.from_env().ping()
        return True
    except Exception:
        return False


pytestmark = pytest.mark.skipif(not _docker_available(), reason="Docker is not available")


@pytest.fixture(scope="module")
def redis_url():
    from testcontainers.community.redis import RedisContainer
    with RedisContainer("redis:8") as r:
        yield f"redis://{r.get_container_host_ip()}:{r.get_exposed_port(6379)}/0"


def run(c):
    return asyncio.run(c)


async def queues(url, *consumers):
    from redis.asyncio import Redis
    redis = Redis.from_url(url)
    await redis.delete("s", "dead")
    return redis, [CommandQueue(redis, "s", "g", c, "dead") for c in consumers]


def test_read_ack_dead_letter_and_cancel_flag(redis_url):
    async def flow():
        redis, (q,) = await queues(redis_url, "w1")
        await q.ensure_group()
        await q.ensure_group()   # idempotent
        await redis.xadd("s", {"type": "RUN", "executionId": "e1", "schema": "1"})
        await redis.xadd("s", {"type": "RUN", "executionId": "e2", "schema": "9"})
        good, bad = await q.read(10, 100)
        assert good.supported() and good.execution_id == "e1" and not bad.supported()
        await q.ack(good.message_id)
        await q.dead_letter(bad, "unsupported")
        pending = await redis.xpending("s", "g")
        [dead] = await redis.xrange("dead")
        assert not await q.cancel_flag("e1")
        await redis.set("rw:cancel:e1", "1")
        flag = await q.cancel_flag("e1")
        await redis.aclose()
        return pending["pending"], dead[1], flag

    pending, dead, flag = run(flow())
    assert pending == 0 and dead[b"reason"] == b"unsupported" and dead[b"executionId"] == b"e2" and flag


def test_idle_messages_are_taken_over_unless_touched(redis_url):
    async def flow():
        redis, (q1, q2) = await queues(redis_url, "w1", "w2")
        await q1.ensure_group()
        await redis.xadd("s", {"type": "RUN", "executionId": "a", "schema": "1"})
        await redis.xadd("s", {"type": "RUN", "executionId": "b", "schema": "1"})
        a, b = await q1.read(10, 100)
        await asyncio.sleep(0.3)
        await q1.touch(a.message_id)          # w1 is still working on a
        taken = await q2.reclaim(min_idle_ms=200, count=10)
        await redis.aclose()
        return [c.execution_id for c in taken]

    assert run(flow()) == ["b"]


def test_presence_heartbeat_and_health_probe(redis_url):
    """Ch.26.3 workers: heartbeat key in Redis and consumer group joined."""
    from redis.asyncio import Redis

    from agent_runtime.queue.commands import healthy

    async def flow():
        redis = Redis.from_url(redis_url)
        await redis.delete("hs")
        q = CommandQueue(redis, "hs", "hg", "host1-42", "dead")
        before = await healthy(redis, "hs", "hg", host="host1")
        await q.announce(30)
        no_group = await healthy(redis, "hs", "hg", host="host1")
        await q.ensure_group()
        ok = await healthy(redis, "hs", "hg", host="host1")
        other_host = await healthy(redis, "hs", "hg", host="host2")
        ttl = await redis.ttl("rw:worker:hg:host1-42")
        stop = asyncio.Event()
        task = asyncio.create_task(q.keep_alive(30, stop))
        await asyncio.sleep(0.05)
        stop.set()
        await task
        await redis.aclose()
        return before, no_group, ok, other_host, ttl

    before, no_group, ok, other_host, ttl = run(flow())
    assert before == (False, "no heartbeat for hg on host1")
    assert no_group[0] is False
    assert ok == (True, "ok")
    assert other_host[0] is False
    assert 0 < ttl <= 30
