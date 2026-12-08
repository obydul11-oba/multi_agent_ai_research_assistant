"""The command streams (blueprint Ch.19.1-19.3, Ch.19.7). Data layer: Redis Streams only, no decisions.

Agent workers form one consumer group on ``rw:agent-commands`` (``RUN``), ingestion workers one on
``rw:ingestion-commands`` (``INGEST``). A message is acknowledged only after the Core has
accepted the outcome; entries left pending by a dead worker are taken over with XAUTOCLAIM; a message with an
unknown schema version goes to a dead-letter stream.
"""
from dataclasses import dataclass

from redis.asyncio import Redis
from redis.exceptions import ResponseError

SUPPORTED_SCHEMA = "1"


@dataclass(frozen=True)
class Command:
    message_id: str
    fields: dict[str, str]

    @property
    def execution_id(self) -> str | None:
        return self.fields.get("executionId")

    @property
    def ingestion_job_id(self) -> str | None:
        return self.fields.get("ingestionJobId")

    def supported(self, kind: str = "RUN") -> bool:
        target = self.execution_id if kind == "RUN" else self.ingestion_job_id
        return self.fields.get("schema") == SUPPORTED_SCHEMA and self.fields.get("type") == kind and bool(target)


class CommandQueue:
    def __init__(self, redis: Redis, stream: str, group: str, consumer: str, dead_letter: str):
        self.redis, self.stream, self.group, self.consumer = redis, stream, group, consumer
        self.dead_letter_stream = dead_letter

    async def ensure_group(self) -> None:
        """Creates the consumer group (and the stream) if missing; existing groups are kept."""
        try:
            await self.redis.xgroup_create(self.stream, self.group, id="0", mkstream=True)
        except ResponseError as e:
            if "BUSYGROUP" not in str(e):
                raise

    async def read(self, count: int, block_ms: int) -> list[Command]:
        """New messages for this consumer (blocks up to ``block_ms``)."""
        reply = await self.redis.xreadgroup(self.group, self.consumer, {self.stream: ">"}, count=count, block=block_ms)
        return [Command(_s(mid), _decode(f)) for _, entries in (reply or []) for mid, f in entries]

    async def reclaim(self, min_idle_ms: int, count: int) -> list[Command]:
        """Takes over messages another consumer left pending for at least ``min_idle_ms`` (Ch.19.7)."""
        reply = await self.redis.xautoclaim(self.stream, self.group, self.consumer, min_idle_time=min_idle_ms,
                                            start_id="0-0", count=count)
        entries = reply[1] if reply else []
        return [Command(_s(mid), _decode(f)) for mid, f in entries if f]

    async def touch(self, message_id: str) -> None:
        """Resets the idle time of a message this consumer is still working on, so other workers do not reclaim it."""
        await self.redis.xclaim(self.stream, self.group, self.consumer, min_idle_time=0,
                                message_ids=[message_id], justid=True)

    async def ack(self, message_id: str) -> None:
        await self.redis.xack(self.stream, self.group, message_id)

    async def dead_letter(self, command: Command, reason: str) -> None:
        await self.redis.xadd(self.dead_letter_stream, {**command.fields, "reason": reason,
                                                        "originalId": command.message_id})
        await self.ack(command.message_id)

    async def cancel_flag(self, execution_id: str) -> bool:
        """``rw:cancel:{id}``, set by the Core when the user cancels a running execution (Ch.13.3)."""
        return bool(await self.redis.exists(f"rw:cancel:{execution_id}"))


def _s(v) -> str:
    return v.decode() if isinstance(v, bytes) else str(v)


def _decode(fields) -> dict[str, str]:
    return {_s(k): _s(v) for k, v in (fields or {}).items()}
