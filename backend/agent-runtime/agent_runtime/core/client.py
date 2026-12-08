"""Client of the Core's internal API for workers (blueprint Ch.19.4-19.7). Data layer: HTTP only, no decisions.

Every call carries a fresh service token (ES256, ``iss=agent-runtime``, ``aud=core-internal``); attempt-scoped calls
also carry the grant from the claim (``X-Execution-Grant``). A 409 on a callback means the attempt was superseded
(another attempt or a finished execution): the worker must stop (Ch.19.7). Results are retried with backoff for up
to ten minutes on network errors and 5xx; after that the worker leaves the stream message unacknowledged.
"""
import asyncio
import random
import time
import uuid
from dataclasses import dataclass
from typing import Any

import httpx

from agent_runtime.core.service_token import mint
from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.schemas.common import ExecutionSpec, Passage
from agent_runtime.schemas.data import DataFile
from agent_runtime.observability import outgoing_traceparent

ISSUER = "agent-runtime"
GRANT_HEADER = "X-Execution-Grant"


class Superseded(Exception):
    """409 on an attempt callback: this attempt is no longer current. Stop work."""


class CoreUnavailable(Exception):
    """The Core could not be reached or kept failing (network error or 5xx)."""


@dataclass(frozen=True)
class Claim:
    spec: ExecutionSpec
    grant: str
    user_answer: str | None
    resume_checkpoint_of: str | None


@dataclass(frozen=True)
class Heartbeat:
    cancel_requested: bool


@dataclass(frozen=True)
class IngestionClaim:
    """Ch.19.4 "Claim ingestion; receive presigned URLs"; how far an earlier attempt got is in ``stage`` and
    ``stored_chunks`` (chunks 0..n-1 embedded with ``stored_model``)."""
    job_id: str
    attempt_no: int
    project_id: str
    document_id: str
    version_id: str
    version_no: int
    filename: str
    sha256: str
    size_bytes: int
    stage: str
    source_url: str
    extraction_put_url: str
    extraction_get_url: str | None
    stored_chunks: int
    stored_model: str | None


class CoreClient:
    def __init__(self, base_url: str, private_key_pem: str, http: httpx.AsyncClient | None = None,
                 timeout_s: float = 10.0, sleep=asyncio.sleep):
        self._key = private_key_pem
        self._http = http or httpx.AsyncClient(base_url=base_url, timeout=timeout_s)
        self._sleep = sleep

    async def aclose(self) -> None:
        await self._http.aclose()

    # ---- calls ------------------------------------------------------------------------------------------------

    async def claim(self, execution_id: str, worker_id: str) -> Claim | None:
        """POST .../attempts. None on 409 (finished, cancelled or owned elsewhere: acknowledge and drop)."""
        r = await self._send("POST", f"/internal/v1/executions/{execution_id}/attempts", json={"workerId": worker_id})
        if r.status_code == 409 or r.status_code == 404:
            return None
        self._check(r)
        body = r.json()
        return Claim(spec=ExecutionSpec.model_validate(body["spec"]), grant=body["grantToken"],
                     user_answer=body.get("userAnswer"), resume_checkpoint_of=body.get("resumeCheckpointOf"))

    async def heartbeat(self, spec: ExecutionSpec, grant: str) -> Heartbeat:
        r = await self._attempt(spec, grant, "heartbeat", None)
        return Heartbeat(cancel_requested=bool(r.json().get("cancelRequested")))

    async def event(self, spec: ExecutionSpec, grant: str, event_type: str, data: dict) -> None:
        await self._attempt(spec, grant, "events", {"type": event_type, "data": data})

    async def tool_logs(self, spec: ExecutionSpec, grant: str, items: list[dict]) -> None:
        if items:
            await self._attempt(spec, grant, "tool-logs", {"items": items})

    async def usage(self, spec: ExecutionSpec, grant: str, items: list[dict]) -> None:
        if items:
            await self._attempt(spec, grant, "usage", {"items": items})

    async def search_knowledge(self, spec: ExecutionSpec, grant: str, queries: list[str], limit: int = 20,
                               embeddings: list[list[float]] | None = None,
                               embedding_model: str | None = None) -> list[Passage]:
        """Authorised retrieval; with query vectors the Core fuses vector and full-text ranks (Ch.15.9)."""
        body: dict[str, Any] = {"queries": queries[:5], "limit": limit}
        if embeddings is not None:
            body |= {"embeddings": embeddings[:5], "embeddingModel": embedding_model}
        r = await self._send("POST", f"/internal/v1/executions/{spec.execution_id}/knowledge/search",
                             json=body, grant=grant)
        if r.status_code == 409:
            raise Superseded("attempt is no longer running")
        self._check(r)
        return [Passage.model_validate(p) for p in r.json()["passages"]]

    async def search_scoped(self, spec: ExecutionSpec, grant: str, query: str, document_ids: list[str],
                            chunk_types: list[str], limit: int, embedding: list[float] | None = None,
                            embedding_model: str | None = None) -> tuple[list[Passage], list[str]]:
        """knowledge_search tool: one query, optionally narrowed to documents of the execution and chunk types."""
        return await self.search_many(spec, grant, [query], document_ids, chunk_types, limit,
                                      None if embedding is None else [embedding], embedding_model)

    async def search_many(self, spec: ExecutionSpec, grant: str, queries: list[str], document_ids: list[str],
                          chunk_types: list[str] | None, limit: int, embeddings: list[list[float]] | None = None,
                          embedding_model: str | None = None) -> tuple[list[Passage], list[str]]:
        """Up to 5 queries fused by the Core, optionally narrowed to documents of the execution and chunk types."""
        body: dict[str, Any] = {"queries": queries[:5], "limit": limit}
        if chunk_types:
            body["chunkTypes"] = chunk_types
        if document_ids:
            body["documentIds"] = document_ids
        if embeddings is not None:
            body |= {"embeddings": embeddings[:5], "embeddingModel": embedding_model}
        r = await self._send("POST", f"/internal/v1/executions/{spec.execution_id}/knowledge/search",
                             json=body, grant=grant)
        if r.status_code == 409:
            raise Superseded(f"knowledge search: attempt {spec.attempt_no} is no longer current")
        self._check(r)
        data = r.json()
        return ([Passage.model_validate(p) for p in data["passages"]],
                [d["documentId"] for d in data.get("omittedDocuments", [])])

    async def document_chunks(self, spec: ExecutionSpec, grant: str, document_id: str, page_from: int | None,
                              page_to: int | None, chunk_types: list[str] | None) -> tuple[str, list[Passage]]:
        """GET .../documents/{id}/chunks: one selected document's passages in reading order (pdf_reader,
        pdf_table_extractor); a page range narrows it. The id comes from a tool call, so it must be a UUID."""
        document_id = str(uuid.UUID(document_id))
        params: dict[str, Any] = {}
        if page_from is not None:
            params["pageFrom"] = page_from
        if page_to is not None:
            params["pageTo"] = page_to
        if chunk_types:
            params["types"] = ",".join(chunk_types)
        r = await self._send("GET", f"/internal/v1/executions/{spec.execution_id}/documents/{document_id}/chunks"
                             + (("?" + "&".join(f"{k}={v}" for k, v in params.items())) if params else ""),
                             grant=grant)
        if r.status_code == 409:
            raise Superseded(f"document read: attempt {spec.attempt_no} is no longer current")
        self._check(r)
        data = r.json()
        return data.get("title") or "", [Passage.model_validate(p) for p in data["chunks"]]

    async def data_file(self, spec: ExecutionSpec, grant: str, data_file_id: str) -> DataFile:
        """GET .../data-files/{id}: the run's data file, profile and text (statistical_compute,
        data_visualization). Any other id is refused by the Core; the refusal goes back to the model."""
        try:
            data_file_id = str(uuid.UUID(data_file_id))
        except ValueError:
            raise AgentError(ErrorClass.INPUT, "DATA_FILE_UNAVAILABLE", "data_file_id is not a valid id") from None
        r = await self._send("GET", f"/internal/v1/executions/{spec.execution_id}/data-files/{data_file_id}",
                             grant=grant)
        code = ""
        if r.status_code in (403, 404, 409):
            try:
                code = r.json().get("code", "")
            except ValueError:
                pass
        if r.status_code == 409 and code == "ATTEMPT_SUPERSEDED":
            raise Superseded(f"data file read: attempt {spec.attempt_no} is no longer current")
        if r.status_code in (403, 404, 409):
            raise AgentError(ErrorClass.INPUT, "DATA_FILE_UNAVAILABLE",
                             "use the data_file_id given in the task; that file is the only one this run can read")
        self._check(r)
        d = r.json()
        return DataFile(data_file_id=d["dataFileId"], filename=d["filename"], row_count=d["rowCount"],
                        delimiter=d["delimiter"], columns=d["columns"], text=d["text"])

    async def context(self, spec: ExecutionSpec, grant: str) -> dict:
        """GET .../context: project header, notes, approved findings and outputs, conversation (Ch.8.2)."""
        r = await self._send("GET", f"/internal/v1/executions/{spec.execution_id}/context", grant=grant)
        if r.status_code == 409:
            raise Superseded(f"context: attempt {spec.attempt_no} is no longer current")
        self._check(r)
        return r.json()

    async def conversation_summary(self, spec: ExecutionSpec, grant: str, through_seq: int, summary: str) -> bool:
        """POST .../conversation-summary; false when another run already moved the summary further."""
        r = await self._attempt(spec, grant, "conversation-summary", {"throughSeq": through_seq, "summary": summary})
        return bool(r.json().get("stored"))

    # ---- ingestion (Ch.19.4) ----------------------------------------------------------------------------------

    async def claim_ingestion(self, job_id: str, worker_id: str) -> IngestionClaim | None:
        """None on 409/404: the job finished, was cancelled or is held by another worker (acknowledge and drop)."""
        r = await self._send("POST", f"/internal/v1/ingestion-jobs/{job_id}/claim", json={"workerId": worker_id})
        if r.status_code in (404, 409):
            return None
        self._check(r)
        b = r.json()
        return IngestionClaim(job_id=b["ingestionJobId"], attempt_no=b["attemptNo"], project_id=b["projectId"],
                              document_id=b["documentId"], version_id=b["documentVersionId"],
                              version_no=b["versionNo"], filename=b["filename"], sha256=b["sha256"],
                              size_bytes=b["sizeBytes"], stage=b["stage"], source_url=b["sourceUrl"],
                              extraction_put_url=b["extraction"]["putUrl"],
                              extraction_get_url=b["extraction"].get("getUrl"),
                              stored_chunks=b["storedChunks"], stored_model=b.get("storedEmbeddingModel"))

    async def ingestion_progress(self, claim: IngestionClaim, stage: str | None, extracted: bool = False) -> None:
        await self._ingestion(claim, "POST", "progress", {"stage": stage, "extracted": extracted})

    async def put_chunks(self, claim: IngestionClaim, model: str, chunks: list[dict]) -> None:
        await self._ingestion(claim, "PUT", "chunks", {"embeddingModel": model, "chunks": chunks})

    async def complete_ingestion(self, claim: IngestionClaim, body: dict, window_s: float = 600.0) -> dict:
        """Final report, retried like a run result (Ch.19.7). Raises Superseded on 409."""
        deadline = time.monotonic() + window_s
        delay = 1.0
        while True:
            try:
                return (await self._ingestion(claim, "POST", "complete", body)).json()
            except CoreUnavailable:
                if time.monotonic() + delay > deadline:
                    raise
                await self._sleep(delay * (0.8 + 0.4 * random.random()))
                delay = min(delay * 2, 60.0)

    async def _ingestion(self, claim: IngestionClaim, method: str, what: str, body: dict) -> httpx.Response:
        r = await self._send(method, f"/internal/v1/ingestion-jobs/{claim.job_id}/{what}",
                             json={**body, "attemptNo": claim.attempt_no})
        if r.status_code == 409:
            raise Superseded(f"{what}: ingestion attempt {claim.attempt_no} is no longer current")
        self._check(r)
        return r

    # ---- results ----------------------------------------------------------------------------------------------

    async def deliver_result(self, spec: ExecutionSpec, grant: str, body: dict, window_s: float = 600.0) -> str:
        """POST .../result, retried with backoff on network errors and 5xx for up to ``window_s`` (Ch.19.7).

        Returns the execution status the Core reports. Raises Superseded on 409, CoreUnavailable when the window
        is spent (the caller must then not acknowledge the stream message).
        """
        deadline = time.monotonic() + window_s
        delay = 1.0
        while True:
            try:
                r = await self._attempt(spec, grant, "result", body)
                return r.json().get("status", "")
            except CoreUnavailable:
                if time.monotonic() + delay > deadline:
                    raise
                await self._sleep(delay * (0.8 + 0.4 * random.random()))
                delay = min(delay * 2, 60.0)

    # ---- plumbing ---------------------------------------------------------------------------------------------

    async def _attempt(self, spec: ExecutionSpec, grant: str, what: str, body: dict | None) -> httpx.Response:
        r = await self._send("POST", f"/internal/v1/executions/{spec.execution_id}/attempts/{spec.attempt_no}/{what}",
                             json=body, grant=grant)
        if r.status_code == 409:
            raise Superseded(f"{what}: attempt {spec.attempt_no} is no longer current")
        self._check(r)
        return r

    async def _send(self, method: str, path: str, json: Any = None, grant: str | None = None) -> httpx.Response:
        headers = {"Authorization": f"Bearer {mint(self._key, ISSUER, [])}"}
        traceparent = outgoing_traceparent()
        if traceparent:
            headers["traceparent"] = traceparent   # the Core continues the run's trace (Ch.19.8)
        if grant:
            headers[GRANT_HEADER] = grant
        try:
            return await self._http.request(method, path, json=json, headers=headers)
        except httpx.HTTPError as e:   # connection refused, timeout, ...
            raise CoreUnavailable(f"{method} {path}: {type(e).__name__}") from e

    @staticmethod
    def _check(r: httpx.Response) -> None:
        if r.status_code >= 500:
            raise CoreUnavailable(f"{r.request.method} {r.request.url.path}: {r.status_code}")
        if r.status_code >= 400:
            code = ""
            try:
                code = r.json().get("code", "")
            except ValueError:
                pass
            raise RuntimeError(f"Core refused {r.request.method} {r.request.url.path}: {r.status_code} {code}")
