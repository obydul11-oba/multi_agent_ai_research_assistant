"""CoreClient against a mocked Core (Ch.19.4-19.7): request shapes, tokens, 409 handling, result retries."""
import asyncio
import json

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

from agent_runtime.core.client import CoreClient, CoreUnavailable, Superseded

KEY = ec.generate_private_key(ec.SECP256R1())
PEM = KEY.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                        serialization.NoEncryption()).decode()
SPEC = {"execution_id": "e1", "attempt_no": 2, "project_id": "p1", "agent_id": "literature-review",
        "agent_version": "1.0.0", "manifest_sha256": "a" * 64, "input": {"question": "q"},
        "granted_tools": {}, "token_budget": 1000, "deadline_epoch_s": 9e9}


def client(handler, sleeps=None):
    async def sleep(s):
        (sleeps if sleeps is not None else []).append(s)
    http = httpx.AsyncClient(base_url="http://core", transport=httpx.MockTransport(handler))
    return CoreClient("http://core", PEM, http=http, sleep=sleep)


def run(c):
    return asyncio.run(c)


def claimed():
    async def flow():
        c = client(lambda r: httpx.Response(200, json={"spec": SPEC, "grantToken": "g", "userAnswer": None,
                                                       "resumeCheckpointOf": None}))
        return await c.claim("e1", "w1")
    return run(flow())


def test_claim_parses_the_spec_and_sends_a_runtime_token():
    seen = {}

    def handler(r: httpx.Request):
        seen["path"], seen["body"] = r.url.path, json.loads(r.content)
        seen["claims"] = jwt.decode(r.headers["Authorization"].removeprefix("Bearer "),
                                    KEY.public_key(), algorithms=["ES256"], audience="core-internal")
        return httpx.Response(200, json={"spec": SPEC, "grantToken": "g", "userAnswer": "rice",
                                         "resumeCheckpointOf": "e0"})

    c = run(client(handler).claim("e1", "w1"))
    assert seen["path"] == "/internal/v1/executions/e1/attempts" and seen["body"] == {"workerId": "w1"}
    assert seen["claims"]["iss"] == "agent-runtime"
    assert (c.spec.attempt_no, c.grant, c.user_answer, c.resume_checkpoint_of) == (2, "g", "rice", "e0")


@pytest.mark.parametrize("code", [404, 409])
def test_claim_of_a_finished_or_owned_run_returns_none(code):
    assert run(client(lambda r: httpx.Response(code, json={"code": "X"})).claim("e1", "w1")) is None


def test_attempt_calls_carry_the_grant_and_409_means_superseded():
    spec = claimed().spec
    seen = []

    def handler(r):
        seen.append((r.url.path, r.headers.get("X-Execution-Grant")))
        return httpx.Response(409, json={"code": "ATTEMPT_SUPERSEDED"})

    with pytest.raises(Superseded):
        run(client(handler).heartbeat(spec, "g"))
    assert seen == [("/internal/v1/executions/e1/attempts/2/heartbeat", "g")]


def test_knowledge_search_returns_passages():
    spec = claimed().spec

    def handler(r):
        assert json.loads(r.content) == {"queries": ["a", "b"], "limit": 20}
        return httpx.Response(200, json={"passages": [{"chunk_id": "c", "document_id": "d", "title": "T",
                                                       "page_start": 3, "section": None, "text": "x"}]})

    [p] = run(client(handler).search_knowledge(spec, "g", ["a", "b"]))
    assert (p.chunk_id, p.page_start) == ("c", 3)


def test_result_is_retried_on_5xx_until_accepted():
    spec = claimed().spec
    replies = [httpx.Response(503), httpx.Response(502), httpx.Response(200, json={"status": "COMPLETED"})]
    sleeps = []
    status = run(client(lambda r: replies.pop(0), sleeps).deliver_result(spec, "g", {"status": "COMPLETED"}))
    assert status == "COMPLETED" and len(sleeps) == 2 and sleeps[1] > sleeps[0] * 1.1


def test_result_gives_up_after_the_window():
    spec = claimed().spec

    def down(r):
        raise httpx.ConnectError("refused")

    with pytest.raises(CoreUnavailable):
        run(client(down).deliver_result(spec, "g", {"status": "COMPLETED"}, window_s=0.0))


def test_4xx_is_an_error_not_a_retry():
    spec = claimed().spec
    with pytest.raises(RuntimeError, match="400 VALIDATION"):
        run(client(lambda r: httpx.Response(400, json={"code": "VALIDATION"})).event(spec, "g", "x", {}))


# ---- ingestion (Ch.19.4) ------------------------------------------------------------------------------------------

CLAIM_BODY = {"ingestionJobId": "j1", "attemptNo": 2, "projectId": "p1", "documentId": "d1",
              "documentVersionId": "v1", "versionNo": 1, "filename": "a.pdf", "sha256": "f" * 64, "sizeBytes": 10,
              "stage": "EMBED", "sourceUrl": "http://s3/src", "extraction": {"putUrl": "http://s3/put",
                                                                            "getUrl": "http://s3/get"},
              "storedChunks": 5, "storedEmbeddingModel": "fake-hash-1024-v1"}


def test_ingestion_claim_progress_chunks_and_completion_carry_the_attempt():
    seen = []

    def handler(r: httpx.Request):
        seen.append((r.method, r.url.path, json.loads(r.content)))
        if r.url.path.endswith("/claim"):
            return httpx.Response(200, json=CLAIM_BODY)
        if r.url.path.endswith("/complete"):
            return httpx.Response(200, json={"jobStatus": "SUCCEEDED", "documentStatus": "READY"})
        return httpx.Response(204)

    async def flow():
        c = client(handler)
        claim = await c.claim_ingestion("j1", "w1")
        await c.ingestion_progress(claim, "CLEAN", extracted=True)
        await c.put_chunks(claim, "m", [{"ordinal": 0}])
        return claim, await c.complete_ingestion(claim, {"outcome": "READY"})

    claim, answer = run(flow())
    assert (claim.attempt_no, claim.stored_chunks, claim.extraction_get_url) == (2, 5, "http://s3/get")
    assert answer["documentStatus"] == "READY"
    assert seen[0] == ("POST", "/internal/v1/ingestion-jobs/j1/claim", {"workerId": "w1"})
    assert seen[1] == ("POST", "/internal/v1/ingestion-jobs/j1/progress",
                       {"stage": "CLEAN", "extracted": True, "attemptNo": 2})
    assert seen[2] == ("PUT", "/internal/v1/ingestion-jobs/j1/chunks",
                       {"embeddingModel": "m", "chunks": [{"ordinal": 0}], "attemptNo": 2})
    assert seen[3][2] == {"outcome": "READY", "attemptNo": 2}


@pytest.mark.parametrize("code", [404, 409])
def test_ingestion_claim_of_a_finished_job_returns_none(code):
    assert run(client(lambda r: httpx.Response(code, json={"code": "X"})).claim_ingestion("j1", "w1")) is None


def test_ingestion_callbacks_of_a_superseded_attempt_raise_and_completion_is_retried():
    from agent_runtime.core.client import IngestionClaim
    claim = IngestionClaim(job_id="j1", attempt_no=1, project_id="p", document_id="d", version_id="v", version_no=1,
                           filename="a.pdf", sha256="f", size_bytes=1, stage="VALIDATE", source_url="u",
                           extraction_put_url="u", extraction_get_url=None, stored_chunks=0, stored_model=None)
    with pytest.raises(Superseded):
        run(client(lambda r: httpx.Response(409, json={"code": "ATTEMPT_SUPERSEDED"})).put_chunks(claim, "m", []))
    replies = iter([httpx.Response(503), httpx.Response(200, json={"jobStatus": "QUEUED"})])
    sleeps = []
    assert run(client(lambda r: next(replies), sleeps).complete_ingestion(claim, {}))["jobStatus"] == "QUEUED"
    assert len(sleeps) == 1


def test_search_sends_query_vectors_with_their_model():
    seen = {}

    def handler(r):
        seen.update(json.loads(r.content))
        return httpx.Response(200, json={"passages": []})

    from agent_runtime.schemas.common import ExecutionSpec
    run(client(handler).search_knowledge(ExecutionSpec.model_validate(SPEC), "g", ["q"], embeddings=[[0.0] * 1024],
                                         embedding_model="m"))
    assert seen["embeddingModel"] == "m" and len(seen["embeddings"][0]) == 1024


def test_object_transfer_downloads_within_a_limit_and_uploads():
    from agent_runtime.core.objects import ObjectTransfer, TransferError
    stored = {}

    def handler(r: httpx.Request):
        if r.method == "PUT":
            stored[r.url.path] = (r.content, r.headers["Content-Type"])
            return httpx.Response(200)
        return httpx.Response(200, content=b"x" * 100) if r.url.path == "/ok" else httpx.Response(403)

    t = ObjectTransfer(httpx.AsyncClient(transport=httpx.MockTransport(handler)))
    assert run(t.download("http://s3/ok", 100)) == b"x" * 100
    with pytest.raises(TransferError, match="larger"):
        run(t.download("http://s3/ok", 99))
    with pytest.raises(TransferError, match="403"):
        run(t.download("http://s3/expired", 100))
    run(t.upload("http://s3/put", b"{}", "application/json"))
    assert stored["/put"] == (b"{}", "application/json")
