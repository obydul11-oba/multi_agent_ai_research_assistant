"""Worker behaviour (Ch.11.10, Ch.13.3, Ch.19.7; Workflows C, F, G of Ch.27) against fakes of the Core and the stream."""
import asyncio
import json
import time

import pytest
from langgraph.checkpoint.memory import InMemorySaver

from agent_runtime.agents.literature_review import LiteratureReviewAgent
from agent_runtime.core.client import Claim, CoreUnavailable, Heartbeat, Superseded
from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.llm.gateway import LLMResponse, ToolCall
from agent_runtime.orchestrator.worker import Worker
from agent_runtime.queue.commands import Command
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.schemas.common import ExecutionSpec, Passage
from agent_runtime.tools.registry import ToolRegistry
from tests.scripted import record_reply
from tests.test_engine import CONFIG, TEXT, final

QUOTE = "reached 91.2 percent accuracy on the held-out"


def spec(execution_id="e1", attempt_no=1, deadline_in=60.0) -> ExecutionSpec:
    return ExecutionSpec(execution_id=execution_id, attempt_no=attempt_no, project_id="p1",
                         agent_id="literature-review", agent_version="1.0.0", manifest_sha256=CONFIG.sha256(),
                         input={"question": "How accurate are the models?", "document_ids": ["d1"]},
                         granted_tools={"knowledge_search": 5}, token_budget=100000,
                         deadline_epoch_s=time.time() + deadline_in)


def command(execution_id="e1", **fields) -> Command:
    return Command("1-0", {"type": "RUN", "executionId": execution_id, "schema": "1", **fields})


class FakeClient:
    def __init__(self, *claims, passages=True):
        self.claims = list(claims)
        self.passages = passages
        self.searches = 0
        self.events: list[tuple[str, dict]] = []
        self.results: list[dict] = []
        self.usage_items: list[dict] = []
        self.tool_items: list[dict] = []
        self.beats = 0
        self.beat_reply: Heartbeat | Exception = Heartbeat(cancel_requested=False)
        self.result_error: Exception | None = None

    async def claim(self, execution_id, worker_id):
        item = self.claims.pop(0)
        if isinstance(item, Exception):
            raise item
        return item

    async def search_knowledge(self, spec, grant, queries, limit=20):
        assert grant == "grant"
        self.searches += 1
        if not self.passages:
            return []
        return [Passage(chunk_id="c1", document_id="d1", title="T", page_start=4, text=TEXT)]

    async def search_many(self, spec, grant, queries, document_ids, chunk_types, limit, embeddings=None,
                          embedding_model=None):
        return await self.search_knowledge(spec, grant, queries), []

    async def event(self, spec, grant, event_type, data):
        self.events.append((event_type, data))

    context_reply: dict = {}
    summaries: list = []

    async def context(self, spec, grant):
        assert grant == "grant"
        return self.context_reply

    async def conversation_summary(self, spec, grant, through_seq, summary):
        self.summaries.append((through_seq, summary))
        return True

    async def heartbeat(self, spec, grant):
        self.beats += 1
        if isinstance(self.beat_reply, Exception):
            raise self.beat_reply
        return self.beat_reply

    async def tool_logs(self, spec, grant, items):
        self.tool_items += items

    async def usage(self, spec, grant, items):
        self.usage_items += items

    async def deliver_result(self, spec, grant, body, window_s=600.0):
        if self.result_error:
            raise self.result_error
        self.results.append(body)
        return body["status"]

    def stages(self):
        return [d["name"] for t, d in self.events if t == "execution.stage"]


class FakeQueue:
    def __init__(self):
        self.acked: list[str] = []
        self.dead: list[tuple[Command, str]] = []
        self.touched = 0
        self.cancel = False

    async def ack(self, message_id):
        self.acked.append(message_id)

    async def dead_letter(self, cmd, reason):
        self.dead.append((cmd, reason))
        self.acked.append(cmd.message_id)

    async def touch(self, message_id):
        self.touched += 1

    async def cancel_flag(self, execution_id):
        return self.cancel


class Script:
    """Scripted LLM: replies, exceptions to raise, or numbers of seconds to hang."""

    def __init__(self, *replies):
        self.replies = list(replies)

    async def complete(self, **kw):
        if (reply := record_reply(kw)) is not None:
            return reply
        item = self.replies.pop(0)
        if isinstance(item, Exception):
            raise item
        if isinstance(item, (int, float)):
            await asyncio.sleep(item)
            raise AssertionError("should have been stopped")
        return item


def claim(s=None, answer=None, resume_of=None) -> Claim:
    return Claim(spec=s or spec(), grant="grant", user_answer=answer, resume_checkpoint_of=resume_of)


def worker(client, llm, queue=None, saver=None, heartbeat_s=15.0):
    agents = AgentRegistry()
    agents.register(LiteratureReviewAgent, CONFIG)
    return Worker(queue or FakeQueue(), client, agents, ToolRegistry(), llm, saver or InMemorySaver(), "w1",
                  heartbeat_s=heartbeat_s)


def run(c):
    return asyncio.run(c)


def test_completed_run_is_delivered_with_its_context_then_acknowledged():
    client, queue = FakeClient(claim()), FakeQueue()
    judge = LLMResponse(text=json.dumps({"verdicts": [{"claim_index": 0, "evidence_index": 0,
                                                        "verdict": "SUPPORTS"}]}))
    run(worker(client, Script(final(QUOTE), judge), queue).handle(command()))
    [result] = client.results
    assert result["status"] == "COMPLETED"
    assert result["output"]["claims"][0]["finding_type"] == "SUPPORTED"
    manifest = result["contextManifest"]
    assert manifest["chunkIds"] == ["c1"] and manifest["retrieval"] == "LEXICAL"
    assert result["evidenceChecks"] == [{"claimIndex": 0, "evidenceIndex": 0, "verdict": "SUPPORTS",
                                         "verifier": {"method": "llm-judge", "model_alias": "fast",
                                                      "numeric": "ok"}}]
    # Lexical-only retrieval is stated as a limitation of the output (Ch.8.2).
    assert any("full-text search only" in x for x in result["output"]["limitations"])
    # U13: Literature Review reads each document on its own before the synthesis call.
    assert client.stages() == ["retrieving_context", "reading_documents", "reasoning", "verifying_evidence"]
    assert [u["purpose"] for u in client.usage_items] == ["agent", "agent", "verification"]
    assert queue.acked == ["1-0"]


def test_claim_refused_with_409_is_acknowledged_without_running():
    client, queue = FakeClient(None), FakeQueue()
    run(worker(client, Script(), queue).handle(command()))
    assert client.results == [] and queue.acked == ["1-0"]


def test_claim_while_core_is_down_leaves_the_message_pending():
    client, queue = FakeClient(CoreUnavailable("down")), FakeQueue()
    run(worker(client, Script(), queue).handle(command()))
    assert queue.acked == [] and queue.dead == []


def test_unknown_schema_version_goes_to_the_dead_letter_stream():
    client, queue = FakeClient(), FakeQueue()
    run(worker(client, Script(), queue).handle(command(schema="2")))
    assert len(queue.dead) == 1 and queue.acked == ["1-0"]


def test_no_passages_fails_as_input_error_without_retry():
    client = FakeClient(claim(), passages=False)
    run(worker(client, Script()).handle(command()))
    [result] = client.results
    assert (result["status"], result["errorClass"], result["errorCode"], result["retryable"]) == \
        ("FAILED", "INPUT", "NO_CONTEXT", False)


def test_transient_failure_then_retry_resumes_from_the_checkpoint():
    saver = InMemorySaver()
    llm = Script(AgentError(ErrorClass.TRANSIENT, "LLM_429", "slow down"), final(QUOTE))
    client = FakeClient(claim(), claim(spec(attempt_no=2)))
    w = worker(client, llm, saver=saver)

    async def flow():
        await w.handle(command())
        await w.handle(command())

    run(flow())
    first, second = client.results
    assert (first["status"], first["errorClass"], first["retryable"]) == ("FAILED", "TRANSIENT", True)
    assert second["status"] == "COMPLETED"
    assert client.searches == 2   # one retrieval plan (d1: dimensions + tables), not repeated on retry
    assert "retrying" in client.stages()


def test_deadline_stops_a_hanging_call():
    client = FakeClient(claim(spec(deadline_in=0.3)))
    run(worker(client, Script(30)).handle(command()))
    [result] = client.results
    assert (result["errorClass"], result["errorCode"], result["retryable"]) == \
        ("POLICY", "DEADLINE_EXCEEDED", False)


def test_cancel_reported_by_the_heartbeat_stops_the_run():
    client = FakeClient(claim())
    client.beat_reply = Heartbeat(cancel_requested=True)
    run(worker(client, Script(30), heartbeat_s=0.05).handle(command()))
    [result] = client.results
    assert (result["status"], result["errorCode"]) == ("CANCELLED", "CANCELLED")


def test_cancel_flag_in_redis_is_seen_between_steps():
    client, queue = FakeClient(claim()), FakeQueue()
    queue.cancel = True
    run(worker(client, Script(), queue).handle(command()))
    assert client.results[0]["status"] == "CANCELLED"


def test_superseded_attempt_stops_and_delivers_nothing():
    client, queue = FakeClient(claim()), FakeQueue()
    client.beat_reply = Superseded("lease lost")
    run(worker(client, Script(30), queue, heartbeat_s=0.05).handle(command()))
    assert client.results == [] and queue.acked == ["1-0"]


def test_heartbeat_renews_the_stream_message():
    client, queue = FakeClient(claim()), FakeQueue()

    class Slow(Script):
        async def complete(self, **kw):
            await asyncio.sleep(0.2)
            return await super().complete(**kw)

    run(worker(client, Slow(final(QUOTE)), queue, heartbeat_s=0.05).handle(command()))
    assert client.beats >= 2 and queue.touched >= 2
    assert client.results[0]["status"] == "COMPLETED"


def test_unexpected_exception_is_an_internal_error():
    client = FakeClient(claim())
    run(worker(client, Script(ValueError("boom"))).handle(command()))
    [result] = client.results
    assert (result["errorClass"], result["errorCode"], result["retryable"]) == ("INTERNAL", "UNHANDLED", False)


def test_unpublished_agent_version_fails_without_retry():
    s = spec().model_copy(update={"agent_version": "9.9.9"})
    client = FakeClient(claim(s))
    run(worker(client, Script()).handle(command()))
    assert (client.results[0]["errorClass"], client.results[0]["errorCode"]) == \
        ("INTERNAL", "AGENT_VERSION_UNAVAILABLE")


def test_question_then_answer():
    ask = LLMResponse(tool_calls=[ToolCall(call_id="1", name="ask_user", arguments={"question": "Which crop?"})])
    client = FakeClient(claim(), claim(spec(), answer="rice"))
    w = worker(client, Script(ask, final(QUOTE)))

    async def flow():
        await w.handle(command())
        await w.handle(command())

    run(flow())
    first, second = client.results
    assert first == {"status": "WAITING_FOR_USER", "question": {"question": "Which crop?"}}
    assert second["status"] == "COMPLETED"


def test_resumed_execution_starts_from_the_failed_runs_checkpoint():
    saver = InMemorySaver()
    llm = Script(AgentError(ErrorClass.TRANSIENT, "LLM_5XX", "down"), final(QUOTE))
    client = FakeClient(claim(spec("e1")), claim(spec("e2"), resume_of="e1"))
    w = worker(client, llm, saver=saver)

    async def flow():
        await w.handle(command("e1"))
        await w.handle(command("e2"))

    run(flow())
    assert [r["status"] for r in client.results] == ["FAILED", "COMPLETED"]
    assert client.searches == 2   # one retrieval plan (d1: dimensions + tables), not repeated


def test_result_not_accepted_in_time_stays_pending():
    client, queue = FakeClient(claim()), FakeQueue()
    client.result_error = CoreUnavailable("down")
    run(worker(client, Script(final(QUOTE)), queue).handle(command()))
    assert queue.acked == []


def test_loop_reads_runs_and_stops():
    client = FakeClient(claim())

    class LoopQueue(FakeQueue):
        sent = False

        async def ensure_group(self):
            pass

        async def reclaim(self, idle_ms, count):
            return []

        async def read(self, count, block_ms):
            if self.sent:
                await asyncio.sleep(block_ms / 1000)
                return []
            self.sent = True
            return [command()]

    queue = LoopQueue()
    w = worker(client, Script(final(QUOTE)), queue)

    async def flow():
        stop = asyncio.Event()
        task = asyncio.create_task(w.run(stop, block_ms=20))
        for _ in range(200):
            if queue.acked:
                break
            await asyncio.sleep(0.01)
        stop.set()
        await task

    run(flow())
    assert queue.acked == ["1-0"] and client.results[0]["status"] == "COMPLETED"


@pytest.mark.parametrize("code", ["CANCELLED"])
def test_failure_body_never_retries_a_cancel(code):
    from agent_runtime.orchestrator.worker import failure
    body = failure(ErrorClass.POLICY, code, "x", status="CANCELLED")
    assert body["retryable"] is False and body["status"] == "CANCELLED"


def test_queries_are_embedded_for_hybrid_search_and_fall_back_to_lexical():
    from agent_runtime.embeddings.fake import MODEL, FakeEmbedder
    from agent_runtime.orchestrator.worker import AttemptCore

    class Recording:
        def __init__(self):
            self.calls = []

        async def search_knowledge(self, spec, grant, queries, limit=20, embeddings=None, embedding_model=None):
            self.calls.append((queries, embeddings, embedding_model))
            return []

    class Broken:
        model = "bge"

        async def embed(self, texts):
            raise RuntimeError("model missing")

    rec = Recording()
    run(AttemptCore(rec, FakeQueue(), claim(), FakeEmbedder()).search_knowledge(spec(), ["rice blast", "yield"]))
    queries, vectors, model = rec.calls[0]
    assert model == MODEL and len(vectors) == 2 and len(vectors[0]) == 1024
    run(AttemptCore(rec, FakeQueue(), claim(), Broken()).search_knowledge(spec(), ["rice"]))
    run(AttemptCore(rec, FakeQueue(), claim()).search_knowledge(spec(), ["rice"]))
    assert rec.calls[1] == (["rice"], None, None) and rec.calls[2] == (["rice"], None, None)
