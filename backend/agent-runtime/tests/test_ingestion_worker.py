"""Ingestion worker against a fake Core and fake object storage (blueprint Ch.15.3, Ch.22, Workflow A of Ch.27.1).
Parsing runs for real, with pypdf in the sandbox process."""
import asyncio
import hashlib
import io
import json
import sys
from pathlib import Path

from pypdf import PdfReader, PdfWriter

from agent_runtime.core.client import CoreUnavailable, IngestionClaim, Superseded
from agent_runtime.core.objects import TransferError
from agent_runtime.embeddings.base import CachingEmbedder
from agent_runtime.embeddings.fake import MODEL, FakeEmbedder
from agent_runtime.ingestion.scan import ScanResult
from agent_runtime.ingestion.worker import IngestionWorker
from agent_runtime.queue.commands import Command
from tests.test_worker import FakeQueue

sys.path.insert(0, str(Path(__file__).parent))
from pdfgen import sample_paper  # noqa: E402

PAPER = sample_paper(body_pages=3)


def claim_for(data: bytes, stored_chunks=0, stored_model=None, saved=False, attempt=1) -> IngestionClaim:
    return IngestionClaim(job_id="j1", attempt_no=attempt, project_id="p1", document_id="d1", version_id="v1",
                          version_no=1, filename="paper.pdf", sha256=hashlib.sha256(data).hexdigest(),
                          size_bytes=len(data), stage="VALIDATE", source_url="mem://source",
                          extraction_put_url="mem://extract", extraction_get_url="mem://extract" if saved else None,
                          stored_chunks=stored_chunks, stored_model=stored_model)


class FakeCore:
    def __init__(self, claim, refuse_progress_after=None):
        self.claim, self.stages, self.batches, self.completed = claim, [], [], []
        self.refuse_progress_after = refuse_progress_after

    async def claim_ingestion(self, job_id, worker_id):
        if isinstance(self.claim, Exception):
            raise self.claim
        return self.claim

    async def ingestion_progress(self, claim, stage, extracted=False):
        self.stages.append((stage, extracted))
        if self.refuse_progress_after is not None and len(self.stages) > self.refuse_progress_after:
            raise Superseded("lease lost")

    async def put_chunks(self, claim, model, chunks):
        self.batches.append((model, chunks))

    async def complete_ingestion(self, claim, body, window_s=600.0):
        self.completed.append(body)
        return {"jobStatus": "SUCCEEDED", "documentStatus": body["outcome"]}


class FakeTransfer:
    def __init__(self, objects):
        self.objects, self.uploads = dict(objects), []

    async def download(self, url, max_bytes):
        if url not in self.objects:
            raise TransferError("GET returned 404")
        return self.objects[url]

    async def upload(self, url, data, content_type):
        self.uploads.append((url, content_type))
        self.objects[url] = data


class Flagging:
    async def scan(self, data):
        return ScanResult(clean=False, engine="clamav", detail="Eicar-Signature FOUND")


def command(job="j1", **fields) -> Command:
    return Command("1-0", {"type": "INGEST", "ingestionJobId": job, "schema": "1"} | fields)


def worker(core, transfer, queue=None, scanner=None, progress_s=30.0, embedder=None, scholarly=None):
    return IngestionWorker(queue or FakeQueue(), core, transfer, embedder or CachingEmbedder(FakeEmbedder()), "w1",
                           scanner=scanner, parser="pypdf", progress_s=progress_s, parse_timeout_s=60,
                           scholarly=scholarly)


def run(c):
    return asyncio.run(c)


def ingest(data=PAPER, claim=None, objects=None, **kw):
    claim = claim or claim_for(data)
    core, transfer, queue = FakeCore(claim), FakeTransfer(objects or {"mem://source": data}), FakeQueue()
    run(worker(core, transfer, queue, **kw).handle(command()))
    return core, transfer, queue


class Registry:
    """A DOI registry that knows the sample paper's DOI, under a different first author (Ch.24.4 MISMATCH)."""
    def __init__(self, fail=False):
        self.fail, self.asked = fail, []

    async def by_doi(self, doi):
        from agent_runtime.scholarly.base import ScholarlyUnavailable, Work
        self.asked.append(doi)
        if self.fail:
            raise ScholarlyUnavailable("offline")
        return "Crossref", Work(provider="crossref", record_id=doi, title="Rice Blast Resistance in Irrigated Fields",
                                authors=["Someone Else"], year=None, doi=doi)


# ---- happy path and resume --------------------------------------------------------------------------------------

def test_a_paper_is_validated_parsed_saved_chunked_embedded_and_completed():
    core, transfer, queue = ingest()
    assert [s for s, _ in core.stages] == ["VALIDATE", "EXTRACT", "CLEAN", "CHUNK", "EMBED", "INDEX"]
    assert ("CLEAN", True) in core.stages                       # the extraction was saved first
    assert transfer.uploads == [("mem://extract", "application/json")]
    assert json.loads(transfer.objects["mem://extract"])["parser"] == "pypdf"
    (body,) = core.completed
    assert body["outcome"] == "READY" and body["embeddingModel"] == MODEL and body["pageCount"] == 5
    chunks = [c for _, batch in core.batches for c in batch]
    assert body["chunkCount"] == len(chunks) and [c["ordinal"] for c in chunks] == list(range(len(chunks)))
    assert all(len(c["embedding"]) == 1024 for c in chunks)
    assert {"TEXT", "REFERENCE"} <= {c["chunkType"] for c in chunks}
    assert body["metadata"]["title"] == "Rice Blast Resistance in Irrigated Fields"
    assert body["pipelineVersion"].startswith("ingest-1/pypdf-")
    assert body["qualityReport"]["scan"] == {"engine": "none", "detail": "not scanned"}
    assert queue.acked == ["1-0"]


def test_a_retry_loads_the_saved_extraction_and_skips_stored_chunks():
    first, transfer, _ = ingest()
    total = first.completed[0]["chunkCount"]
    claim = claim_for(PAPER, stored_chunks=2, stored_model=MODEL, saved=True, attempt=2)
    core = FakeCore(claim)
    run(worker(core, FakeTransfer(transfer.objects)).handle(command()))
    assert "EXTRACT" not in [s for s, _ in core.stages]
    sent = [c["ordinal"] for _, batch in core.batches for c in batch]
    assert sent == list(range(2, total))
    assert core.completed[0]["qualityReport"]["resumedFromChunk"] == 2 and core.completed[0]["chunkCount"] == total


def test_stored_chunks_of_another_model_are_embedded_again():
    claim = claim_for(PAPER, stored_chunks=3, stored_model="other-model")
    core, _, _ = ingest(claim=claim)
    assert core.batches[0][1][0]["ordinal"] == 0


def test_an_unreadable_saved_extraction_is_parsed_again():
    claim = claim_for(PAPER, saved=True)
    core, _, _ = ingest(claim=claim, objects={"mem://source": PAPER, "mem://extract": b"{not json"})
    assert "EXTRACT" in [s for s, _ in core.stages] and core.completed[0]["outcome"] == "READY"


def test_pages_without_text_make_the_document_partial():
    data = sample_paper(body_pages=1, scanned_pages=2)
    core, _, _ = ingest(data=data)
    body = core.completed[0]
    assert body["outcome"] == "PARTIAL" and "2 pages have no extractable text" in body["warnings"][0]


# ---- rejections and failures ------------------------------------------------------------------------------------

def rejected(core):
    (body,) = core.completed
    assert body["outcome"] == "FAILED" and body["errorCode"] == "FILE_REJECTED" and body["retryable"] is False
    return body["message"]


def test_files_that_are_not_pdfs_or_are_flagged_or_locked_are_rejected_without_retry():
    html = b"<html>" + b"x" * 100
    assert rejected(ingest(data=html)[0]) == "The file is not a PDF"
    assert "malware scanner (Eicar-Signature FOUND)" in rejected(ingest(scanner=Flagging())[0])
    writer = PdfWriter(clone_from=PdfReader(io.BytesIO(PAPER)))
    writer.encrypt(user_password="open-me", owner_password="o", algorithm="AES-256")
    out = io.BytesIO()
    writer.write(out)
    assert rejected(ingest(data=out.getvalue())[0]) == "The PDF is password-protected"
    assert rejected(ingest(data=b"%PDF-1.7\n" + b"garbage " * 50)[0]) == "The PDF could not be opened"


def test_a_stored_file_that_does_not_match_its_hash_fails_as_retryable():
    claim = claim_for(PAPER)
    core, _, queue = ingest(claim=claim, objects={"mem://source": PAPER + b"tampered"})
    (body,) = core.completed
    assert body["outcome"] == "FAILED" and body["retryable"] is True and "SHA-256" in body["message"]
    assert queue.acked == ["1-0"]


def test_an_embedding_failure_is_retryable():
    class Broken:
        model = "bge"

        async def embed(self, texts):
            from agent_runtime.embeddings.base import EmbeddingError
            raise EmbeddingError("out of memory")

    core, _, _ = ingest(embedder=Broken())
    body = core.completed[0]
    assert body["errorCode"] == "INGESTION_UNAVAILABLE" and body["retryable"] is True


# ---- claims, supersession and the queue -------------------------------------------------------------------------

def test_a_job_that_cannot_be_claimed_is_acknowledged_and_a_core_outage_leaves_it_pending():
    queue = FakeQueue()
    run(worker(FakeCore(None), FakeTransfer({}), queue).handle(command()))
    assert queue.acked == ["1-0"]
    queue = FakeQueue()
    run(worker(FakeCore(CoreUnavailable("down")), FakeTransfer({}), queue).handle(command()))
    assert queue.acked == []


def test_unsupported_commands_are_dead_lettered():
    queue = FakeQueue()
    run(worker(FakeCore(None), FakeTransfer({}), queue).handle(command(schema="2")))
    assert len(queue.dead) == 1
    queue = FakeQueue()
    run(worker(FakeCore(None), FakeTransfer({}), queue).handle(Command("2-0", {"type": "RUN", "executionId": "e",
                                                                               "schema": "1"})))
    assert len(queue.dead) == 1


def test_a_superseded_attempt_stops_and_reports_nothing():
    core = FakeCore(claim_for(PAPER), refuse_progress_after=2)
    queue = FakeQueue()
    run(worker(core, FakeTransfer({"mem://source": PAPER}), queue).handle(command()))
    assert core.completed == [] and core.batches == [] and queue.acked == ["1-0"]


def test_progress_renews_the_lease_and_the_stream_message_while_parsing():
    core, queue = FakeCore(claim_for(PAPER)), FakeQueue()
    run(worker(core, FakeTransfer({"mem://source": PAPER}), queue, progress_s=0.05).handle(command()))
    assert queue.touched >= 1 and core.completed[0]["outcome"] == "READY"
    assert any(stage is not None for stage, _ in core.stages)


def test_loop_reads_ingest_commands_and_stops():
    class StreamQueue(FakeQueue):
        def __init__(self):
            super().__init__()
            self.pending = [command()]

        async def ensure_group(self):
            pass

        async def reclaim(self, idle_ms, n):
            return []

        async def read(self, n, block_ms):
            out, self.pending = self.pending[:n], self.pending[n:]
            if not out:
                await asyncio.sleep(0.01)
            return out

    async def flow():
        queue, core = StreamQueue(), FakeCore(claim_for(PAPER))
        w = worker(core, FakeTransfer({"mem://source": PAPER}), queue)
        stop = asyncio.Event()
        task = asyncio.create_task(w.run(stop, block_ms=10))
        for _ in range(400):
            if queue.acked:
                break
            await asyncio.sleep(0.05)
        stop.set()
        await task
        return queue, core

    queue, core = run(flow())
    assert queue.acked == ["1-0"] and core.completed[0]["outcome"] == "READY"


def test_the_printed_doi_is_checked_against_its_registry_and_a_network_failure_stays_unverified():
    registry = Registry()
    core, _, _ = ingest(scholarly=registry)
    meta = core.completed[0]["metadata"]
    assert registry.asked == [meta["doi"]]
    assert meta["verification"]["status"] == "MISMATCH" and meta["verification"]["registry"] == "Crossref"
    assert meta["verification"]["mismatches"]
    core, _, _ = ingest(scholarly=Registry(fail=True))
    assert core.completed[0]["metadata"]["verification"] == {"status": "UNVERIFIED", "registry": None,
                                                              "mismatches": []}
    core, _, _ = ingest()
    assert "verification" not in core.completed[0]["metadata"]
