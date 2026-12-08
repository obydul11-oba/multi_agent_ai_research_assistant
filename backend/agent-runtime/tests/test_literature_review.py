"""Literature Review Agent (U13; blueprint Ch.12.4, Ch.11.5, Ch.23.6): per-document retrieval and extraction, the
platform's checks of each record, synthesis, the merged matrix, document tools and their citable passages."""
import asyncio
import json
import time

import httpx
from langgraph.checkpoint.memory import InMemorySaver

from agent_runtime.agents.literature_review import (NOT_REPORTED, LiteratureReviewAgent, LiteratureReviewInput,
                                                    MatrixCell, PaperRecord)
from agent_runtime.core.client import CoreClient
from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.llm.fake import FakeLLMGateway
from agent_runtime.llm.gateway import LLMResponse, ToolCall
from agent_runtime.orchestrator.engine import ExecutionEngine
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.registry.config import AgentConfig
from agent_runtime.schemas.common import Claim, EvidenceRef, ExecutionSpec, Passage
from agent_runtime.tools.adapters import citable_passages, document_tools
from agent_runtime.tools.registry import ToolContext, ToolRegistry

CONFIG = AgentConfig(
    id="literature-review", version="1.0.0", name="Literature Review Agent",
    description="Compares and synthesises papers.", role="Careful literature reviewer.",
    instructions="Synthesise only what the passages state.",
    capabilities=["literature.summarize", "literature.compare"],
    tools={"knowledge_search": 10, "pdf_reader": 10, "pdf_table_extractor": 10},
    model={"model_alias": "reasoning", "temperature": 0.2, "max_output_tokens": 4000},
    execution={"timeout_s": 600, "max_attempts": 3, "max_tool_rounds": 4, "max_repairs": 1,
               "token_budget": 250000})
AGENT = LiteratureReviewAgent(CONFIG)
DOCS = [f"d{i}" for i in range(1, 7)]


def run(c):
    return asyncio.run(c)


def passage(doc: str, n: int, text: str, kind: str = "TEXT", page: int = 2) -> Passage:
    return Passage(chunk_id=f"{doc}-c{n}", document_id=doc, title=f"Paper {doc}", page_start=page, text=text,
                   chunk_type=kind)


def corpus(doc: str) -> list[Passage]:
    return [passage(doc, 1, f"Our methodology for {doc} used a convolutional network trained on drone images."),
            passage(doc, 2, f"The dataset for {doc} contains 1200 labelled field images from three seasons."),
            passage(doc, 3, "Table 3: results | accuracy | 91.2 | recall | 88.0 |", "TABLE", 5)]


class PlanCore:
    """Answers retrieval plans per document; documents listed in ``empty`` have no readable passages."""

    def __init__(self, empty=()):
        self.empty, self.plans, self.stages = set(empty), [], []

    async def search_plan(self, spec, plan):
        self.plans.append(plan)
        found = []
        for r in plan:
            for d in r.document_ids:
                if d not in self.empty:
                    found += [p for p in corpus(d) if r.chunk_types is None or p.chunk_type in r.chunk_types]
        return found, sorted(self.empty)

    async def search_knowledge(self, spec, queries):
        raise AssertionError("a per-document agent searches through its plan")

    async def project_context(self, spec):
        return {"omittedDocuments": [{"documentId": d, "filename": f"{d}.pdf", "status": "PROCESSING"}
                                     for d in sorted(self.empty)]}

    async def save_conversation_summary(self, spec, through_seq, summary):
        return True

    async def emit(self, spec, event_type, payload):
        self.stages.append(payload)

    async def cancel_requested(self, spec):
        return False


def spec(docs, tools=None) -> ExecutionSpec:
    return ExecutionSpec(execution_id="e1", attempt_no=1, project_id="p1", agent_id="literature-review",
                         agent_version="1.0.0", manifest_sha256=CONFIG.sha256(),
                         input={"question": "How accurate are blast detectors?", "document_ids": docs},
                         granted_tools=tools or {}, token_budget=250_000, deadline_epoch_s=time.time() + 60)


def engine(llm, core, tools=None):
    agents = AgentRegistry()
    agents.register(LiteratureReviewAgent, CONFIG)
    return ExecutionEngine(agents, tools or ToolRegistry(), llm, core, InMemorySaver())


# ---- retrieval plan and record checks ----------------------------------------------------------------------------

def test_retrieval_runs_within_each_document_with_a_table_search():
    data = LiteratureReviewInput(question="How accurate are blast detectors?", document_ids=["a", "b", "a"])
    plan = AGENT.retrieval_plan(data)
    assert [(r.document_ids, r.chunk_types) for r in plan] == [
        (["a"], ["TEXT", "TABLE", "ABSTRACT"]), (["a"], ["TABLE"]),
        (["b"], ["TEXT", "TABLE", "ABSTRACT"]), (["b"], ["TABLE"])]
    assert plan[0].queries == [f"How accurate are blast detectors? {d}" for d in data.dimensions]


def test_record_check_keeps_cited_values_and_reports_the_rest_as_not_reported():
    data = LiteratureReviewInput(question="How accurate are blast detectors?", document_ids=["d1"],
                                 dimensions=["methodology", "dataset", "results", "limitations", "models"])
    ps = corpus("d1")
    record = PaperRecord(document_id="d1", summary="s", summary_chunk_ids=["d1-c1", "elsewhere"], cells=[
        MatrixCell(dimension="Methodology", value="CNN on drone images", chunk_ids=["d1-c1"]),
        MatrixCell(dimension="dataset", value="1,200 field images", chunk_ids=["d1-c2"]),
        MatrixCell(dimension="results", value="accuracy 94.5", chunk_ids=["d1-c3"]),          # 94.5 is not there
        MatrixCell(dimension="limitations", value="small sample", chunk_ids=["d2-c1"])],      # another document
        findings=[Claim(statement="Accuracy was 91.2.", finding_type="SUPPORTED",
                        evidence=[EvidenceRef(chunk_id="d1-c3", quote="made-up quote that is not in it")])])
    checked, notes = AGENT.check_record(record, ps, data)
    assert [(c.dimension, c.value, c.chunk_ids) for c in checked.cells] == [
        ("methodology", "CNN on drone images", ["d1-c1"]), ("dataset", "1,200 field images", ["d1-c2"]),
        ("results", NOT_REPORTED, []), ("limitations", NOT_REPORTED, []), ("models", NOT_REPORTED, [])]
    assert checked.summary_chunk_ids == ["d1-c1"]
    assert checked.findings[0].finding_type == "UNVERIFIED" and not checked.findings[0].evidence
    joined = " ".join(notes)
    assert "numbers not in its cited passages (94.5)" in joined and "cites no passage" in joined
    assert "no cell for 'models'" in joined


# ---- end to end on the fake provider -----------------------------------------------------------------------------

def test_fake_review_reads_each_document_then_synthesises_and_reports_missing_ones():
    core = PlanCore(empty={"d3"})
    out = run(engine(FakeLLMGateway(), core).run(spec(["d2", "d1", "d3"])))
    assert out["status"] == "COMPLETED"
    result = out["output"]
    assert [r["document_id"] for r in result["matrix"]] == ["d2", "d1"]          # input order, d3 missing
    assert [p["document_id"] for p in result["paper_summaries"]] == ["d2", "d1"]
    cells = {c["dimension"]: c for c in result["matrix"][0]["cells"]}
    assert cells["methodology"]["chunk_ids"] == ["d2-c1"] and cells["dataset"]["chunk_ids"] == ["d2-c2"]
    assert cells["results"]["chunk_ids"] == ["d2-c3"]                          # the table was pulled
    assert cells["limitations"]["value"] == NOT_REPORTED
    assert any("d3.pdf" in x for x in result["limitations"])
    assert any("are 'not reported'" in x for x in result["limitations"])
    assert "2 documents report their methodology." in result["common_findings"]
    assert result["claims"] and all(c["finding_type"] == "SUPPORTED" for c in result["claims"] if c["evidence"])
    assert out["context_manifest"]["documents"] == {"read": ["d2", "d1"], "missing": ["d3"]}
    assert [s["name"] for s in core.stages] == ["retrieving_context", "reading_documents", "reasoning"]


class Counting(FakeLLMGateway):
    """The fake provider, failing once on the ``fail_at``-th record call."""

    def __init__(self, fail_at=None):
        self.records, self.fail_at = 0, fail_at

    async def complete(self, **kw):
        if kw["response_schema"].get("title") == "PaperRecord":
            self.records += 1
            if self.records == self.fail_at:
                raise AgentError(ErrorClass.TRANSIENT, "LLM_5XX", "down")
        return await super().complete(**kw)


def test_a_retry_does_not_read_documents_already_read():
    llm = Counting(fail_at=6)                    # the second batch of four fails
    e, s = engine(llm, PlanCore()), spec(DOCS)

    async def flow():
        try:
            await e.run(s)
        except AgentError:
            pass
        return await e.run(s)

    out = run(flow())
    assert out["status"] == "COMPLETED" and len(out["output"]["matrix"]) == 6
    assert llm.records == 4 + 2 + 2              # batch 1, failed batch 2, batch 2 again


def test_a_record_that_never_matches_its_schema_leaves_the_document_missing():
    class Broken(FakeLLMGateway):
        async def complete(self, **kw):
            if kw["response_schema"].get("title") == "PaperRecord":
                return LLMResponse(text='{"document_id": "d1"}')
            return await super().complete(**kw)

    out = run(engine(Broken(), PlanCore()).run(spec(["d1", "d2"])))
    assert out["output"]["matrix"] == []
    assert any("did not match its schema" in n for n in out["validation_notes"])
    assert any("no readable passages" in x for x in out["output"]["limitations"])


# ---- document tools ----------------------------------------------------------------------------------------------

def reader(chunks):
    calls = []

    async def read(document_id, page_from, page_to, types):
        calls.append((document_id, page_from, page_to, types))
        return "Paper d1", [c for c in chunks if types is None or c.chunk_type in types]
    return read, calls


def test_pdf_reader_marks_passages_and_they_become_citable():
    read, calls = reader(corpus("d1"))
    pdf_reader, tables = document_tools(read)
    ctx = ToolContext(execution_id="e1", project_id="p1")
    out = run(pdf_reader.handler(ctx, pdf_reader.input_model(document_id="d1", page_start=1, page_end=5)))
    assert calls == [("d1", 1, 5, None)]
    assert [p.page for p in out.pages] == [2, 5]
    assert out.pages[0].text.startswith("[[chunk:d1-c1]] Our methodology")
    cited = citable_passages("pdf_reader", out.model_dump())
    assert [(p.chunk_id, p.page_start) for p in cited] == [("d1-c1", 2), ("d1-c2", 2), ("d1-c3", 5)]
    assert cited[1].text == corpus("d1")[1].text

    t = run(tables.handler(ctx, tables.input_model(document_id="d1")))
    assert calls[-1] == ("d1", None, None, ["TABLE"])
    assert [(x.chunk_id, x.page, x.caption) for x in t.tables] == [("d1-c3", 5, "Table 3: results | accuracy | 91.2 | "
                                                                                 "recall | 88.0 |")]
    assert [p.chunk_id for p in citable_passages("pdf_table_extractor", t.model_dump())] == ["d1-c3"]


def test_pdf_reader_stops_at_its_size_limit():
    big = [passage("d1", i, "x" * 15_000) for i in range(4)]
    read, _ = reader(big)
    pdf_reader, _ = document_tools(read)
    out = run(pdf_reader.handler(ToolContext(execution_id="e1", project_id="p1"),
                                 pdf_reader.input_model(document_id="d1", page_start=1, page_end=2)))
    assert out.truncated and out.pages[0].text.count("[[chunk:") == 2


def test_a_quote_from_a_table_read_by_a_tool_counts_as_evidence():
    """The synthesis call reads a table with pdf_table_extractor and quotes it: the quote stays SUPPORTED."""
    class Tooling(FakeLLMGateway):
        async def complete(self, **kw):
            if kw["response_schema"].get("title") == "LiteratureReviewOutput":
                if kw["tools"]:
                    return LLMResponse(tool_calls=[ToolCall(call_id="t1", name="pdf_table_extractor",
                                                            arguments={"document_id": "d9"})])
                return LLMResponse(text=json.dumps({
                    "summary": "s", "limitations": [], "matrix": [],
                    "claims": [{"statement": "Recall was 77.5 in the extra table.", "finding_type": "SUPPORTED",
                                "evidence": [{"chunk_id": "d9-t1", "quote": "Table 9: recall | 77.5 | extra"}]}]}))
            return await super().complete(**kw)

    async def read(document_id, page_from, page_to, types):
        return "Paper d9", [Passage(chunk_id="d9-t1", document_id="d9", title="Paper d9", page_start=7,
                                    text="Table 9: recall | 77.5 | extra", chunk_type="TABLE")]

    tools = ToolRegistry().with_tools(*document_tools(read))
    out = run(engine(Tooling(), PlanCore(), tools).run(spec(["d1"], {"pdf_table_extractor": 5})))
    [claim] = out["output"]["claims"]
    assert claim["finding_type"] == "SUPPORTED" and claim["evidence"][0]["chunk_id"] == "d9-t1"


# ---- Core client and the worker's plan search ------------------------------------------------------------------

def test_client_reads_a_document_with_a_page_range_and_rejects_ids_that_are_not_uuids():
    seen = []

    def handler(request: httpx.Request):
        seen.append(request)
        return httpx.Response(200, json={"documentId": "x", "title": "Paper", "chunks": [
            {"chunk_id": "c1", "document_id": "11111111-1111-1111-1111-111111111111", "version_no": 1,
             "title": "Paper", "page_start": 2, "page_end": 2, "section": None, "chunk_type": "TABLE",
             "text": "t", "score": 0.0}]})

    from tests.test_core_client import claimed, client as client_with
    client = client_with(handler)
    s = claimed().spec
    doc = "11111111-1111-1111-1111-111111111111"
    title, chunks = run(client.document_chunks(s, "grant", doc, 1, 3, ["TABLE"]))
    assert title == "Paper" and chunks[0].chunk_type == "TABLE"
    assert seen[0].url.path == f"/internal/v1/executions/{s.execution_id}/documents/{doc}/chunks"
    assert dict(seen[0].url.params) == {"pageFrom": "1", "pageTo": "3", "types": "TABLE"}
    assert seen[0].headers["X-Execution-Grant"] == "grant"
    try:
        run(client.document_chunks(s, "grant", "../../admin", None, None, None))
        raise AssertionError("expected a ValueError")
    except ValueError:
        pass
    assert len(seen) == 1


def test_the_worker_embeds_each_plan_query_once_and_merges_the_answers():
    from agent_runtime.orchestrator.worker import AttemptCore
    from agent_runtime.schemas.common import RetrievalRequest

    class Embed:
        model, batches = "fake-1", []

        async def embed(self, texts):
            self.batches.append(list(texts))
            return [[0.0] * 1024 for _ in texts]

    class Client:
        def __init__(self):
            self.calls = []

        async def search_many(self, spec, grant, queries, document_ids, chunk_types, limit, embeddings, model):
            self.calls.append((tuple(queries), tuple(document_ids), len(embeddings or []), model))
            d = document_ids[0]
            return [passage(d, 1, "same chunk"), passage(d, 2, "other")], (["dx"] if d == "a" else [])

    from types import SimpleNamespace
    client, embed = Client(), Embed()
    core = AttemptCore(client, None, SimpleNamespace(grant="g", spec=None), embed)
    plan = [RetrievalRequest(queries=["q1", "q2"], document_ids=["a"]), RetrievalRequest(queries=["q3"],
                                                                                          document_ids=["a"]),
            RetrievalRequest(queries=["q1", "q2"], document_ids=["b"])]
    found, omitted = run(core.search_plan(None, plan))
    assert embed.batches == [["q1", "q2", "q3"]]
    assert sorted(c[:3] for c in client.calls) == [(("q1", "q2"), ("a",), 2), (("q1", "q2"), ("b",), 2),
                                                   (("q3",), ("a",), 1)]
    assert [p.chunk_id for p in found] == ["a-c1", "a-c2", "b-c1", "b-c2"] and omitted == ["dx"]
    assert core.lexical_only is False


# ---- evaluation harness (Ch.12.4 measures) -------------------------------------------------------------------------

def test_review_scorer_measures_coverage_cell_accuracy_and_support_precision():
    from pathlib import Path

    from agent_runtime.evals.review import score
    gold = json.loads((Path(__file__).resolve().parents[3] / "evals/agents/literature-review/gold-sample.json")
                      .read_text())
    run_file = {
        "titles": {"x1": "Drone Imaging for Rice Blast Detection", "x2": "Smartphone Photos for Blast Screening"},
        "output": {"matrix": [{"document_id": "x1", "cells": [
            {"dimension": "methodology", "value": "A Convolutional network on drone images"},
            {"dimension": "dataset", "value": "1200 images"},
            {"dimension": "results", "value": "accuracy 90 percent"},           # wrong number
            {"dimension": "limitations", "value": "not reported"}]}]},          # gold has a value
        "evidenceChecks": [{"verdict": "SUPPORTS"}, {"verdict": "PARTIAL"}, {"verdict": "UNCHECKED"}],
    }
    s = score(gold, run_file)
    assert s["document_coverage"] == 0.5 and s["cells"] == 8
    assert s["cell_accuracy"] == 0.25                     # 2 right of 8; the missing paper's 4 cells count wrong
    assert s["evidence_support_precision"] == 0.5 and s["evidence_items"] == 2
    assert s["not_reported_rate"] == 0.25
    assert {(e["document"][:5], e["dimension"]) for e in s["errors"]} >= {("Drone", "results"), ("Drone", "limitations"),
                                                                         ("Smart", "limitations")}
