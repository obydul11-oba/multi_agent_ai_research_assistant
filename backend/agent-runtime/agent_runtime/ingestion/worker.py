"""Ingestion worker (blueprint Ch.15.3 steps 4-6, Ch.22, Ch.19.7; Workflow A of Ch.27.1).

One process reads ``INGEST`` commands from the ``rw:ingestion-commands`` consumer group and, for each one:

1. claims the job from the Core and receives presigned URLs (409/404: finished or held elsewhere, acknowledge);
2. VALIDATE: downloads the PDF, checks size and SHA-256 against the claim, ``%PDF`` bytes, the malware scan,
   encryption and the 500-page limit; a failure here rejects the file with a readable reason (not retried);
3. EXTRACT: parses in a sandboxed process (Docling, falling back to pypdf and marking the document PARTIAL) and saves
   the raw extraction, unless an earlier attempt saved one: then it is loaded instead;
4. CLEAN and CHUNK (deterministic), then EMBED in batches and send chunk and vector batches, skipping the ordinals an
   earlier attempt already stored with the same model;
5. completes with READY, PARTIAL or FAILED, retrying delivery for up to ten minutes, and acknowledges afterwards.

A progress call every ``progress_s`` renews the lease and records the stage. A 409 on any callback means the job is
no longer this attempt's (lease lost, document deleted): the worker stops and delivers nothing. Unexpected errors are
reported as retryable; the Core retries up to three attempts.
"""
import asyncio
import hashlib
import json
import logging
import os
import signal
import socket
import tempfile
import time

from agent_runtime.core.client import CoreClient, CoreUnavailable, IngestionClaim, Superseded
from agent_runtime.core.objects import ObjectTransfer, TransferError
from agent_runtime.embeddings.base import Embedder, EmbeddingError
from agent_runtime.ingestion import sandbox
from agent_runtime.ingestion.chunker import Chunk, embedding_text
from agent_runtime.ingestion.pipeline import PIPELINE_VERSION, process
from agent_runtime.ingestion.scan import NoScanner, ScanError
from agent_runtime.queue.commands import Command, CommandQueue
from agent_runtime.schemas.ingestion import ParsedDocument
from agent_runtime.tools.citations import validate_doi
from agent_runtime.observability import bind, configure_logging, continue_trace

log = logging.getLogger("agent_runtime.ingestion")

MAX_BYTES = 50 * 1024 * 1024     # Ch.22.1: up to 50 MB
MAX_PAGES = 500                  # Ch.22.1: up to 500 pages
PDF_MAGIC = b"%PDF-"
CHUNK_BATCH = 64


class Rejected(Exception):
    """The file cannot be accepted (Ch.22.1 "Reject with a readable reason"); retrying would not help."""


class Stage:
    def __init__(self, value: str):
        self.value = value


class IngestionWorker:
    def __init__(self, queue: CommandQueue, client: CoreClient, transfer: ObjectTransfer, embedder: Embedder,
                 worker_id: str, scanner=None, parser: str = "auto", concurrency: int = 1,
                 progress_s: float = 30.0, parse_timeout_s: float = 600.0, parse_memory_mb: int = 0,
                 result_window_s: float = 600.0, reclaim_idle_s: float = 300.0, embed_batch: int = 32,
                 scholarly=None):
        self.scholarly = scholarly
        self.queue, self.client, self.transfer, self.embedder = queue, client, transfer, embedder
        self.worker_id, self.scanner = worker_id, scanner or NoScanner()
        self.parser = sandbox.available_parser(parser)
        self.concurrency, self.progress_s = concurrency, progress_s
        self.parse_timeout_s, self.parse_memory_mb = parse_timeout_s, parse_memory_mb
        self.result_window_s, self.reclaim_idle_s, self.embed_batch = result_window_s, reclaim_idle_s, embed_batch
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
                log.exception("reading the ingestion stream failed")
                await asyncio.sleep(1.0)
                continue
            for command in commands:
                task = asyncio.create_task(self.handle(command), name=f"ingest-{command.ingestion_job_id}")
                self.tasks.add(task)
                task.add_done_callback(self.tasks.discard)
        if self.tasks:
            _, pending = await asyncio.wait(self.tasks, timeout=grace_s)
            for task in pending:
                task.cancel()
            await asyncio.gather(*pending, return_exceptions=True)

    # ---- one command ------------------------------------------------------------------------------------------

    async def handle(self, command: Command) -> None:
        continue_trace(command.traceparent)   # own task: this context belongs to this command (Ch.19.8)
        bind(ingestionJobId=command.ingestion_job_id)
        if not command.supported("INGEST"):
            log.warning("dead-lettering unsupported command %s: %s", command.message_id, command.fields)
            await self.queue.dead_letter(command, "unsupported type or schema version")
            return
        job = command.ingestion_job_id
        try:
            claim = await self.client.claim_ingestion(job, self.worker_id)
        except CoreUnavailable:
            log.warning("claim for ingestion job %s failed; leaving the message pending", job)
            return
        except Exception as e:
            log.error("claim for ingestion job %s refused: %s", job, e)
            await self.queue.dead_letter(command, f"claim refused: {e}"[:500])
            return
        if claim is None:
            await self.queue.ack(command.message_id)
            return
        bind(attemptNo=claim.attempt_no, projectId=claim.project_id)
        if await self.attempt(command, claim):
            await self.queue.ack(command.message_id)

    async def attempt(self, command: Command, claim: IngestionClaim) -> bool:
        """Processes one claimed attempt and reports it. Returns whether the message may be acknowledged."""
        stage = Stage(claim.stage)
        work = asyncio.create_task(self.pipeline(claim, stage))
        beat = asyncio.create_task(self._progress(command, claim, stage, work))
        try:
            body = await work
        except Superseded:
            log.info("ingestion attempt %s of %s was superseded", claim.attempt_no, claim.job_id)
            return True
        except asyncio.CancelledError:
            if beat.done() and isinstance(beat.exception(), Superseded):
                return True
            raise
        except Rejected as e:
            body = failed("FILE_REJECTED", str(e), retryable=False)
        except (TransferError, ScanError, EmbeddingError, sandbox.SandboxError, CoreUnavailable) as e:
            body = failed("INGESTION_UNAVAILABLE", f"{type(e).__name__}: {e}", retryable=True)
        except Exception as e:   # a bug or an unexpected file: retried, then FAILED with the reason
            log.exception("ingestion job %s failed", claim.job_id)
            body = failed("INGESTION_ERROR", f"{type(e).__name__}: {e}", retryable=True)
        finally:
            beat.cancel()
            await asyncio.gather(beat, return_exceptions=True)
        try:
            answer = await self.client.complete_ingestion(claim, body, self.result_window_s)
        except Superseded:
            return True
        except CoreUnavailable:
            log.warning("could not report ingestion job %s; leaving the message pending", claim.job_id)
            return False
        log.info("ingestion job %s: %s, document %s", claim.job_id, answer.get("jobStatus"),
                 answer.get("documentStatus"))
        return True

    async def _progress(self, command: Command, claim: IngestionClaim, stage: Stage, work: asyncio.Task) -> None:
        while not work.done():
            await asyncio.sleep(self.progress_s)
            try:
                await self.client.ingestion_progress(claim, stage.value)
                await self.queue.touch(command.message_id)
            except Superseded:
                work.cancel()
                raise
            except Exception:   # transient: the 120 s lease outlives a few missed renewals
                log.warning("progress for ingestion job %s failed", claim.job_id, exc_info=True)

    # ---- pipeline ---------------------------------------------------------------------------------------------

    async def pipeline(self, claim: IngestionClaim, stage: Stage) -> dict:
        async def enter(name: str, extracted: bool = False) -> None:
            stage.value = name
            await self.client.ingestion_progress(claim, name, extracted)

        await enter("VALIDATE")
        data = await self.transfer.download(claim.source_url, MAX_BYTES)
        if len(data) != claim.size_bytes or hashlib.sha256(data).hexdigest() != claim.sha256:
            raise TransferError("the stored file does not match its recorded size and SHA-256")
        if not data.startswith(PDF_MAGIC):
            raise Rejected("The file is not a PDF")
        scan = await self.scanner.scan(data)
        if not scan.clean:
            raise Rejected(f"The file was flagged by the malware scanner ({scan.detail})")

        with tempfile.TemporaryDirectory(prefix="rw-ingest-") as tmp:
            path = os.path.join(tmp, "document.pdf")
            with open(path, "wb") as f:
                f.write(data)
            try:
                facts = await sandbox.inspect(path, min(120.0, self.parse_timeout_s), self.parse_memory_mb)
            except sandbox.SandboxError as e:
                raise Rejected("The PDF could not be opened") from e
            if facts.encrypted:
                raise Rejected("The PDF is password-protected")
            if facts.page_count < 1:
                raise Rejected("The PDF has no pages")
            if facts.page_count > MAX_PAGES:
                raise Rejected(f"The PDF has {facts.page_count} pages; the limit is {MAX_PAGES}")

            parsed = await self._saved_extraction(claim)
            if parsed is None:
                await enter("EXTRACT")
                parsed = await self._parse(path)
                await self.transfer.upload(claim.extraction_put_url, parsed.model_dump_json().encode(),
                                           "application/json")
                await enter("CLEAN", extracted=True)

        await enter("CHUNK")
        done = process(parsed)
        title = done.metadata.get("title") or claim.filename

        await enter("EMBED")
        model = self.embedder.model
        start = claim.stored_chunks if claim.stored_model == model and claim.stored_chunks <= len(done.chunks) else 0
        for i in range(start, len(done.chunks), CHUNK_BATCH):
            batch = done.chunks[i:i + CHUNK_BATCH]
            vectors: list[list[float]] = []
            for j in range(0, len(batch), self.embed_batch):
                vectors += await self.embedder.embed([embedding_text(title, c) for c in batch[j:j + self.embed_batch]])
            await self.client.put_chunks(claim, model, [chunk_body(c, v) for c, v in zip(batch, vectors, strict=True)])
        await enter("INDEX")

        if self.scholarly is not None and done.metadata.get("doi"):
            done.metadata["verification"] = await self._verify(done.metadata)
        quality = dict(done.quality) | {"scan": {"engine": scan.engine, "detail": scan.detail},
                                        "resumedFromChunk": start}
        return {"outcome": done.outcome, "pageCount": parsed.page_count or facts.page_count,
                "chunkCount": len(done.chunks), "embeddingModel": model,
                "pipelineVersion": f"{PIPELINE_VERSION}/{parsed.parser}-{parsed.parser_version}"[:100],
                "warnings": done.warnings[:50], "qualityReport": quality, "metadata": done.metadata}

    async def _verify(self, meta: dict) -> dict:
        """Ch.24.4: check the DOI printed in an uploaded paper against its registry; failures stay UNVERIFIED."""
        authors = meta.get("authors") or []
        try:
            out = await validate_doi(self.scholarly, meta["doi"], meta.get("title"), authors[0] if authors else None,
                                     meta.get("year"))
        except Exception as exc:  # noqa: BLE001 - verification never fails an ingestion
            log.warning("DOI verification failed: %s", exc)
            return {"status": "UNVERIFIED", "registry": None, "mismatches": []}
        return {"status": out.status.value, "registry": out.registry, "mismatches": list(out.mismatches)}

    async def _saved_extraction(self, claim: IngestionClaim) -> ParsedDocument | None:
        """Ch.22.1: a retry restarts from the last stage whose output was saved."""
        if not claim.extraction_get_url:
            return None
        try:
            raw = await self.transfer.download(claim.extraction_get_url, 200 * 1024 * 1024)
            parsed = ParsedDocument.model_validate(json.loads(raw))
        except (TransferError, ValueError) as e:
            log.warning("saved extraction of job %s unusable (%s); parsing again", claim.job_id, e)
            return None
        log.info("ingestion job %s resumes from its saved extraction", claim.job_id)
        return parsed

    async def _parse(self, path: str) -> ParsedDocument:
        try:
            return await sandbox.parse(self.parser, path, self.parse_timeout_s, self.parse_memory_mb)
        except sandbox.SandboxError as e:
            if self.parser == "pypdf":
                raise Rejected("The PDF could not be read") from e
            log.warning("%s failed (%s); falling back to plain text extraction", self.parser, e)
        try:
            doc = await sandbox.parse("pypdf", path, self.parse_timeout_s, self.parse_memory_mb)
        except sandbox.SandboxError as e:
            raise Rejected("The PDF could not be read") from e
        doc.warnings.append("The layout-aware parser failed; plain text extraction was used "
                            "(headings and tables may be missing)")
        return doc


def chunk_body(c: Chunk, vector: list[float]) -> dict:
    return {"ordinal": c.ordinal, "chunkType": c.chunk_type, "sectionPath": c.section_path,
            "pageStart": c.page_start, "pageEnd": c.page_end, "content": c.content, "tokenCount": c.token_count,
            "locator": c.locator, "embedding": vector}


def failed(code: str, message: str, retryable: bool) -> dict:
    return {"outcome": "FAILED", "errorCode": code, "message": message[:2000], "retryable": retryable}


# ---- process entry point ------------------------------------------------------------------------------------------

async def serve() -> None:
    from redis.asyncio import Redis

    from agent_runtime.embeddings.factory import create_embedder
    from agent_runtime.ingestion.scan import create_scanner
    from agent_runtime.scholarly.factory import create_scholarly
    from agent_runtime.resilience import configure as configure_breakers
    from agent_runtime.settings import get_settings

    settings = get_settings()
    if not settings.agent_runtime_private_key:
        raise SystemExit("AGENT_RUNTIME_PRIVATE_KEY is not set (see docs/KEYS.md)")
    worker_id = settings.worker_id or f"{socket.gethostname()}-{os.getpid()}"
    redis = Redis.from_url(settings.redis_url)
    client = CoreClient(settings.core_api_url, settings.agent_runtime_private_key)
    transfer = ObjectTransfer()
    queue = CommandQueue(redis, settings.ingest_stream, settings.ingest_group, worker_id,
                         settings.ingest_dead_letter_stream)
    worker = IngestionWorker(queue, client, transfer, create_embedder(settings), worker_id,
                             create_scanner(settings), settings.pdf_parser, settings.ingest_concurrency,
                             settings.ingest_progress_s, settings.parser_timeout_s, settings.parser_memory_mb,
                             settings.worker_result_retry_s, embed_batch=settings.embedding_batch,
                             scholarly=create_scholarly(settings, redis))
    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGTERM, signal.SIGINT):
        loop.add_signal_handler(sig, stop.set)
    log.info("ingestion worker %s reading %s as %s (parser %s, embeddings %s, scanner %s)", worker_id,
             settings.ingest_stream, settings.ingest_group, worker.parser, worker.embedder.model,
             settings.malware_scanner)
    configure_breakers(settings.breaker_failures, settings.breaker_reset_s)
    sandbox.configure(settings.parse_network_isolation)
    log.info("parse sandbox network isolation: %s", sandbox.isolation_in_effect())
    if settings.parse_network_isolation == "namespace" and not sandbox.namespace_available():
        raise SystemExit("PARSE_NETWORK_ISOLATION=namespace but this host does not allow network namespaces")
    presence = asyncio.create_task(queue.keep_alive(settings.presence_ttl_s, stop))
    try:
        await worker.run(stop)
        stop.set()
        await presence
        log.info("ingestion worker %s stopped", worker_id)
    finally:
        await client.aclose()
        await transfer.aclose()
        await worker.scholarly.aclose()
        await redis.aclose()


def main() -> None:
    from agent_runtime.settings import get_settings
    configure_logging(get_settings().log_format)
    asyncio.run(serve())


if __name__ == "__main__":
    main()
