"""Agent worker (blueprint Ch.11.10, Ch.13.3, Ch.19.7; Workflows C, F and G of Ch.27).

One process reads ``RUN`` commands from the Redis consumer group, at most ``worker_concurrency`` at a time, and for
each one:

1. claims the attempt from the Core (409/404: the run is finished or owned elsewhere, acknowledge and drop);
2. for a resumed execution, copies the source execution's checkpoints into an empty thread (Workflow G);
3. runs the :class:`ExecutionEngine` under the attempt deadline, while a heartbeat renews the lease every 15 s,
   flushes buffered tool logs and token usage, and keeps the stream message from being reclaimed;
4. classifies the outcome (Ch.27.8) and delivers it, retrying for up to ten minutes;
5. acknowledges the stream message only after the Core has accepted the outcome.

A 409 on any callback means this attempt was superseded (the lease expired and the run moved on, or it was
cancelled and closed): the worker stops at once and delivers nothing. A cancel request (heartbeat flag or the
``rw:cancel:{id}`` key) stops the run and reports CANCELLED. If the Core cannot be reached the message stays
pending; another worker takes it over with XAUTOCLAIM, and the Core's reaper and reconciler cover the rest.
"""
import asyncio
import logging
import os
import signal
import socket
import time
from collections.abc import Callable
from typing import Any

from langgraph.checkpoint.base import BaseCheckpointSaver

from agent_runtime.core.client import Claim, CoreClient, CoreUnavailable, Superseded
from agent_runtime.embeddings.base import Embedder
from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.knowledge.verification import EvidenceChecker
from agent_runtime.tools.adapters import data_tools, document_tools, knowledge_tool
from agent_runtime.llm.gateway import LLMGateway
from agent_runtime.orchestrator.engine import ExecutionEngine
from agent_runtime.queue.commands import Command, CommandQueue
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.schemas.common import ExecutionSpec, Passage, RetrievalRequest
from agent_runtime.tools.registry import ToolRegistry
from agent_runtime.observability import bind, configure_logging, continue_trace

log = logging.getLogger("agent_runtime.worker")

#: Engine stage names -> Core event types the worker callback accepts (Ch.19.5).
#: Searches of one retrieval plan running at once against the Core.
PLAN_CONCURRENCY = 4
EVENT_TYPES = {"stage": "execution.stage", "tool": "execution.tool"}
MESSAGE_MAX = 1000


class AttemptCore:
    """The engine's view of the Core for one attempt: carries the grant and buffers logs until the next flush."""

    def __init__(self, client: CoreClient, queue: CommandQueue, claim: Claim, embedder: Embedder | None = None):
        self.client, self.queue, self.claim, self.embedder = client, queue, claim, embedder
        self.cancelled = False
        self.lexical_only = False
        self._tool_logs: list[dict] = []
        self._usage: list[dict] = []

    @property
    def spec(self) -> ExecutionSpec:
        return self.claim.spec

    # ---- engine CoreApi ---------------------------------------------------------------------------------------

    async def search_knowledge(self, spec: ExecutionSpec, queries: list[str]) -> list[Passage]:
        """Hybrid search when an embedder is configured (Ch.15.9); lexical only if embedding fails."""
        queries = queries[:5]
        if self.embedder is not None and queries:
            try:
                vectors = await self.embedder.embed(queries)
            except Exception:
                log.warning("query embedding failed; searching lexically", exc_info=True)
            else:
                return await self.client.search_knowledge(spec, self.claim.grant, queries, embeddings=vectors,
                                                          embedding_model=self.embedder.model)
        self.lexical_only = True
        return await self.client.search_knowledge(spec, self.claim.grant, queries)

    async def tool_search(self, query: str, document_ids: list[str], chunk_types: list[str], limit: int
                          ) -> tuple[list[Passage], list[str]]:
        """Backs the knowledge_search tool for this attempt; hybrid when the query can be embedded."""
        vector, model = None, None
        if self.embedder is not None:
            try:
                [vector] = await self.embedder.embed([query])
                model = self.embedder.model
            except Exception:
                log.warning("query embedding failed; tool search is lexical", exc_info=True)
        return await self.client.search_scoped(self.spec, self.claim.grant, query, document_ids, chunk_types, limit,
                                               vector, model)

    async def search_plan(self, spec: ExecutionSpec, plan: list[RetrievalRequest]
                          ) -> tuple[list[Passage], list[str]]:
        """A retrieval plan (Ch.23.6): every distinct query is embedded once, the searches run a few at a time."""
        queries = list(dict.fromkeys(q for r in plan for q in r.queries))
        vectors: dict[str, list[float]] = {}
        model = None
        if self.embedder is not None and queries:
            try:
                vectors = dict(zip(queries, await self.embedder.embed(queries), strict=True))
                model = self.embedder.model
            except Exception:
                log.warning("query embedding failed; searching lexically", exc_info=True)
        if not vectors:
            self.lexical_only = True
        gate = asyncio.Semaphore(PLAN_CONCURRENCY)

        async def one(r: RetrievalRequest) -> tuple[list[Passage], list[str]]:
            async with gate:
                return await self.client.search_many(
                    spec, self.claim.grant, r.queries, r.document_ids, r.chunk_types, r.limit,
                    [vectors[q] for q in r.queries] if vectors else None, model)

        found: list[Passage] = []
        seen: set[str] = set()
        omitted: list[str] = []
        for passages, gone in await asyncio.gather(*(one(r) for r in plan)):
            found += [p for p in passages if p.chunk_id not in seen and not seen.add(p.chunk_id)]
            omitted += [d for d in gone if d not in omitted]
        return found, omitted

    async def read_document(self, document_id: str, page_from: int | None, page_to: int | None,
                            chunk_types: list[str] | None) -> tuple[str, list[Passage]]:
        """Backs pdf_reader and pdf_table_extractor for this attempt."""
        return await self.client.document_chunks(self.spec, self.claim.grant, document_id, page_from, page_to,
                                                 chunk_types)

    async def document_passages(self, spec: ExecutionSpec, document_id: str) -> list[Passage]:
        """A document read whole (``BaseAgent.full_document``): its chunks in reading order, as many as one read
        returns (the Core caps a read at 200 chunks)."""
        _, chunks = await self.client.document_chunks(spec, self.claim.grant, document_id, None, None, None)
        return chunks

    async def read_data_file(self, data_file_id: str):
        """Backs statistical_compute and data_visualization for this attempt."""
        return await self.client.data_file(self.spec, self.claim.grant, data_file_id)

    async def project_context(self, spec: ExecutionSpec) -> dict | None:
        return await self.client.context(spec, self.claim.grant)

    async def save_conversation_summary(self, spec: ExecutionSpec, through_seq: int, summary: str) -> bool:
        return await self.client.conversation_summary(spec, self.claim.grant, through_seq, summary)

    async def emit(self, spec: ExecutionSpec, event_type: str, payload: dict) -> None:
        await self.client.event(spec, self.claim.grant, EVENT_TYPES.get(event_type, event_type), payload)

    async def cancel_requested(self, spec: ExecutionSpec) -> bool:
        if not self.cancelled:
            self.cancelled = await self.queue.cancel_flag(spec.execution_id)
        return self.cancelled

    # ---- buffered logs ----------------------------------------------------------------------------------------

    def tool_log(self, record: dict) -> None:
        if record["tool_id"] not in self.spec.granted_tools:
            # A denied call to a tool outside the grant: the Core only stores calls to granted tools.
            log.info("denied call to ungranted tool %s in %s", record["tool_id"], self.spec.execution_id)
            return
        self._tool_logs.append({"callId": record["call_id"], "toolId": record["tool_id"],
                                "outcome": record["outcome"], "argsRedacted": {"sha256": record["args_digest"]},
                                "latencyMs": record["latency_ms"]})

    def usage_log(self, record: dict) -> None:
        self._usage.append({"purpose": record["purpose"], "provider": record["provider"], "model": record["model"],
                            "inputTokens": record["input_tokens"], "outputTokens": record["output_tokens"],
                            "latencyMs": record.get("latency_ms")})

    async def flush(self) -> None:
        tool_logs, self._tool_logs = self._tool_logs, []
        usage, self._usage = self._usage, []
        try:
            await self.client.tool_logs(self.spec, self.claim.grant, tool_logs)
            await self.client.usage(self.spec, self.claim.grant, usage)
        except CoreUnavailable:
            # Keep them for the next flush; usage must reach the cost cap eventually.
            self._tool_logs[:0], self._usage[:0] = tool_logs, usage
            raise


class Worker:
    def __init__(self, queue: CommandQueue, client: CoreClient, agents: AgentRegistry, tools: ToolRegistry,
                 llm: LLMGateway, checkpointer: BaseCheckpointSaver, worker_id: str, concurrency: int = 4,
                 heartbeat_s: float = 15.0, result_window_s: float = 600.0, reclaim_idle_s: float = 120.0,
                 clock: Callable[[], float] = time.time, embedder: Embedder | None = None,
                 verification: bool = True, sources: Any = None):
        self.queue, self.client, self.agents, self.tools = queue, client, agents, tools
        self.embedder, self.verification, self.sources = embedder, verification, sources
        self.llm, self.checkpointer, self.worker_id = llm, checkpointer, worker_id
        self.concurrency, self.heartbeat_s = concurrency, heartbeat_s
        self.result_window_s, self.reclaim_idle_s = result_window_s, reclaim_idle_s
        self.clock = clock
        self.tasks: set[asyncio.Task] = set()

    # ---- loop -------------------------------------------------------------------------------------------------

    async def run(self, stop: asyncio.Event, block_ms: int = 1000, grace_s: float = 30.0) -> None:
        await self.queue.ensure_group()
        last_reclaim = 0.0
        while not stop.is_set():
            free = self.concurrency - len(self.tasks)
            if free <= 0:
                await asyncio.wait(self.tasks, timeout=1.0, return_when=asyncio.FIRST_COMPLETED)
                continue
            try:
                commands: list[Command] = []
                if time.monotonic() - last_reclaim >= self.reclaim_idle_s / 4:
                    last_reclaim = time.monotonic()
                    commands = await self.queue.reclaim(int(self.reclaim_idle_s * 1000), free)
                if not commands:
                    commands = await self.queue.read(free, block_ms)
            except Exception:  # Redis down: back off, the messages are safe in the stream
                log.exception("reading the command stream failed")
                await asyncio.sleep(1.0)
                continue
            for command in commands:
                self.spawn(command)
        await self.drain(grace_s)

    def spawn(self, command: Command) -> asyncio.Task:
        task = asyncio.create_task(self.handle(command), name=f"run-{command.execution_id}")
        self.tasks.add(task)
        task.add_done_callback(self.tasks.discard)
        return task

    async def drain(self, grace_s: float) -> None:
        """On shutdown: let runs finish for ``grace_s``, then stop them unacknowledged (they will be reclaimed)."""
        if not self.tasks:
            return
        _, pending = await asyncio.wait(self.tasks, timeout=grace_s)
        for task in pending:
            task.cancel()
        await asyncio.gather(*pending, return_exceptions=True)

    # ---- one command ------------------------------------------------------------------------------------------

    async def handle(self, command: Command) -> None:
        # Runs in its own task: the log context below belongs to this command only (Ch.19.8, Ch.26.1).
        continue_trace(command.traceparent)
        bind(executionId=command.execution_id)
        if not command.supported():
            log.warning("dead-lettering unsupported command %s: %s", command.message_id, command.fields)
            await self.queue.dead_letter(command, "unsupported type or schema version")
            return
        try:
            claim = await self.client.claim(command.execution_id, self.worker_id)
        except CoreUnavailable:
            log.warning("claim for %s failed; leaving the message pending", command.execution_id)
            return
        except Exception as e:
            log.error("claim for %s refused: %s", command.execution_id, e)
            await self.queue.dead_letter(command, f"claim refused: {e}"[:500])
            return
        if claim is None:
            await self.queue.ack(command.message_id)
            return
        bind(attemptNo=claim.spec.attempt_no, projectId=claim.spec.project_id)
        try:
            delivered = await self.attempt(command, claim)
        except Superseded:
            log.info("attempt %s of %s was superseded", claim.spec.attempt_no, claim.spec.execution_id)
            delivered = True   # the Core moved on: nothing to deliver for this attempt
        if delivered:
            await self.queue.ack(command.message_id)

    async def attempt(self, command: Command, claim: Claim) -> bool:
        """Runs one claimed attempt and delivers its outcome. Returns whether the message may be acknowledged."""
        spec = claim.spec
        core = AttemptCore(self.client, self.queue, claim, self.embedder)
        checker = EvidenceChecker(self.llm, core.usage_log) if self.verification else None
        tools = self.tools.with_tools(knowledge_tool(core.tool_search), *document_tools(core.read_document),
                                      *data_tools(core.read_data_file))
        engine = ExecutionEngine(self.agents, tools, self.llm, core, self.checkpointer,
                                 core.tool_log, core.usage_log, checker, self.sources)
        run = asyncio.create_task(self._run(engine, core, claim))
        stopped: dict[str, Any] = {}
        beat = asyncio.create_task(self._heartbeat(command, core, run, stopped))
        try:
            body = await run
        except asyncio.CancelledError:
            if asyncio.current_task().cancelling():
                raise   # the worker itself is shutting down
            if "superseded" in stopped:
                raise stopped["superseded"] from None
            body = failure(ErrorClass.POLICY, "CANCELLED", "cancel requested", status="CANCELLED")
        finally:
            beat.cancel()
            await asyncio.gather(beat, return_exceptions=True)
        try:
            await core.flush()
        except CoreUnavailable:
            log.warning("could not flush logs of %s before the result", spec.execution_id)
        try:
            status = await self.client.deliver_result(spec, claim.grant, body, self.result_window_s)
        except CoreUnavailable:
            log.error("result of %s not delivered within %ss; leaving it pending", spec.execution_id,
                      self.result_window_s)
            return False
        except Superseded:
            raise
        except Exception:
            log.exception("result of %s refused by the Core", spec.execution_id)
            return True   # a 4xx will not change on retry; the Core's sweeper closes the run
        log.info("execution %s attempt %s -> %s", spec.execution_id, spec.attempt_no, status)
        return True

    async def _run(self, engine: ExecutionEngine, core: AttemptCore, claim: Claim) -> dict:
        spec = claim.spec
        try:
            async with asyncio.timeout(max(0.0, spec.deadline_epoch_s - self.clock())):
                if claim.resume_checkpoint_of:
                    await self._copy_checkpoint(str(claim.resume_checkpoint_of), spec.execution_id)
                if spec.attempt_no > 1:
                    await core.emit(spec, "stage", {"name": "retrying", "attempt": spec.attempt_no})
                result = await engine.run(spec, claim.user_answer)
        except TimeoutError:
            return failure(ErrorClass.POLICY, "DEADLINE_EXCEEDED", "the execution deadline passed")
        except AgentError as e:
            if e.code == "CANCELLED":
                return failure(e.error_class, e.code, str(e), status="CANCELLED")
            return failure(e.error_class, e.code, str(e), retry_after=getattr(e, "retry_after_s", None))
        except (Superseded, asyncio.CancelledError):
            raise
        except Exception as e:  # a bug, not the model: never retried (Ch.27.8)
            log.exception("unhandled error in %s", spec.execution_id)
            return failure(ErrorClass.INTERNAL, "UNHANDLED", f"{type(e).__name__}: {e}")
        if result["status"] == "WAITING_FOR_USER":
            return {"status": "WAITING_FOR_USER", "question": result["question"]}
        manifest = result.get("context_manifest") or {"chunkIds": result["context_chunk_ids"]}
        return {"status": "COMPLETED", "output": result["output"], "validationNotes": result["validation_notes"],
                "tokens": result["tokens"], "contextManifest": manifest,
                "evidenceChecks": result.get("evidence_checks", []),
                "sourceChecks": result.get("source_checks", [])}

    async def _heartbeat(self, command: Command, core: AttemptCore, run: asyncio.Task, stopped: dict) -> None:
        """Renews the lease and flushes logs every ``heartbeat_s``; stops the run on cancel or supersession."""
        while not run.done():
            await asyncio.sleep(self.heartbeat_s)
            try:
                beat = await self.client.heartbeat(core.spec, core.claim.grant)
                await self.queue.touch(command.message_id)
                await core.flush()
            except Superseded as e:
                stopped["superseded"] = e
                run.cancel()
                return
            except Exception:
                # Transient: the lease (60 s) outlives a few missed beats.
                log.warning("heartbeat for %s failed", core.spec.execution_id, exc_info=True)
                continue
            if beat.cancel_requested and not core.cancelled:
                core.cancelled = True
                run.cancel()
                return

    async def _copy_checkpoint(self, source: str, target: str) -> None:
        """Workflow G: a resumed execution starts from the failed one's last checkpoint, once."""
        config = {"configurable": {"thread_id": target}}
        if await self.checkpointer.aget_tuple(config) is not None:
            return
        try:
            await self.checkpointer.acopy_thread(source, target)   # PostgreSQL: the whole history
        except NotImplementedError:
            await copy_latest_checkpoint(self.checkpointer, source, target)


async def copy_latest_checkpoint(saver: BaseCheckpointSaver, source: str, target: str) -> None:
    """Portable fallback for savers without ``acopy_thread``: the latest checkpoint and its pending writes."""
    src = await saver.aget_tuple({"configurable": {"thread_id": source}})
    if src is None:
        return
    ns = src.config["configurable"].get("checkpoint_ns", "")
    new_config = await saver.aput({"configurable": {"thread_id": target, "checkpoint_ns": ns}}, src.checkpoint,
                                  src.metadata, src.checkpoint.get("channel_versions", {}))
    by_task: dict[str, list[tuple[str, Any]]] = {}
    for task_id, channel, value in src.pending_writes or []:
        by_task.setdefault(task_id, []).append((channel, value))
    for task_id, writes in by_task.items():
        await saver.aput_writes(new_config, writes, task_id)


def failure(error_class: ErrorClass, code: str, message: str, status: str = "FAILED",
            retry_after: int | None = None) -> dict:
    body = {"status": status, "errorClass": error_class.value, "errorCode": code,
            "errorMessage": message[:MESSAGE_MAX],
            "retryable": error_class in (ErrorClass.TRANSIENT, ErrorClass.OUTPUT)}
    if retry_after is not None:
        body["retryAfterSeconds"] = int(retry_after)
    return body


# ---- process entry point ------------------------------------------------------------------------------------------

async def serve() -> None:
    from redis.asyncio import Redis

    from agent_runtime.embeddings.factory import create_embedder
    from agent_runtime.scholarly.factory import create_scholarly
    from agent_runtime.tools.adapters import build_tool_registry
    from agent_runtime.tools.datasets import create_datasets
    from agent_runtime.tools.citations import SourceVerifier
    from agent_runtime.llm.factory import build_llm_gateway
    from agent_runtime.orchestrator.bootstrap import build_agent_registry
    from agent_runtime.orchestrator.checkpoint import postgres_checkpointer, retention_loop
    from agent_runtime.resilience import configure as configure_breakers
    from agent_runtime.settings import get_settings

    settings = get_settings()
    if not settings.agent_runtime_private_key:
        raise SystemExit("AGENT_RUNTIME_PRIVATE_KEY is not set (see docs/KEYS.md)")
    if not settings.runtime_database_url:
        raise SystemExit("RUNTIME_DATABASE_URL is not set (see docs/KEYS.md)")
    worker_id = settings.worker_id or f"{socket.gethostname()}-{os.getpid()}"
    redis = Redis.from_url(settings.redis_url)
    scholarly = create_scholarly(settings, redis)
    datasets = create_datasets(settings)
    client = CoreClient(settings.core_api_url, settings.agent_runtime_private_key)
    queue = CommandQueue(redis, settings.command_stream, settings.command_group, worker_id,
                         settings.dead_letter_stream)
    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGTERM, signal.SIGINT):
        loop.add_signal_handler(sig, stop.set)
    configure_breakers(settings.breaker_failures, settings.breaker_reset_s)
    try:
        async with postgres_checkpointer(settings.runtime_database_url) as saver:
            background = [asyncio.create_task(queue.keep_alive(settings.presence_ttl_s, stop)),
                          asyncio.create_task(retention_loop(saver, settings.checkpoint_retention_days,
                                                             settings.retention_interval_s, stop))]
            worker = Worker(queue, client, build_agent_registry(), build_tool_registry(scholarly, datasets),
                            build_llm_gateway(settings),
                            saver, worker_id, settings.worker_concurrency, settings.worker_heartbeat_s,
                            settings.worker_result_retry_s, settings.worker_reclaim_idle_s,
                            embedder=create_embedder(settings), verification=settings.verification_enabled,
                            sources=SourceVerifier(scholarly))
            log.info("worker %s reading %s as %s (concurrency %s)", worker_id, settings.command_stream,
                     settings.command_group, settings.worker_concurrency)
            await worker.run(stop)
            stop.set()
            await asyncio.gather(*background, return_exceptions=True)
            log.info("worker %s stopped", worker_id)
    finally:
        await client.aclose()
        await scholarly.aclose()
        await datasets.aclose()
        await redis.aclose()


def main() -> None:
    from agent_runtime.settings import get_settings
    configure_logging(get_settings().log_format)
    asyncio.run(serve())


if __name__ == "__main__":
    main()
