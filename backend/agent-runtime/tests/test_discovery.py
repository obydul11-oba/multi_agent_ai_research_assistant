"""Research Discovery (blueprint Ch.12.3), scholarly sources (Ch.16.2-16.3) and citation verification (Ch.24.4)."""
import asyncio
import json
import time
from urllib.parse import parse_qs

import httpx
import pytest
from langgraph.checkpoint.memory import InMemorySaver

from agent_runtime.agents.research_discovery import (CandidateSource, ResearchDiscoveryAgent, ResearchDiscoveryInput,
                                                     ResearchDiscoveryOutput)
from agent_runtime.catalog.manifests import load_manifests
from agent_runtime.llm.fake import FakeLLMGateway
from agent_runtime.orchestrator.engine import ExecutionEngine
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.scholarly.base import MemoryLimiter, Work, family_name, fingerprint, normalise_doi
from agent_runtime.scholarly.fake import FakeScholarly
from agent_runtime.scholarly.live import LiveScholarly
from agent_runtime.schemas.common import ExecutionSpec, Passage
from agent_runtime.tools.adapters import build_tool_registry, knowledge_tool
from agent_runtime.tools.catalog import CitationStyle, ReferenceFormatterInput, ReferenceItem
from agent_runtime.tools.citations import SourceVerifier, lookup, validate_doi
from agent_runtime.tools.formatting import format_references
from agent_runtime.tools.registry import ToolGateway


def run(c):
    return asyncio.run(c)


# ---- live clients against a mock transport -----------------------------------------------------------------------

OPENALEX_WORK = {
    "id": "https://openalex.org/W123", "doi": "https://doi.org/10.1000/ABC", "display_name": "Rice blast in fields",
    "publication_year": 2021, "authorships": [{"author": {"display_name": "Ana Rao"}}],
    "primary_location": {"source": {"display_name": "Plant Disease"}, "landing_page_url": "https://x.org/a"},
    "open_access": {"is_oa": True, "oa_url": "https://x.org/a.pdf"}, "cited_by_count": 12,
    "abstract_inverted_index": {"Blast": [0], "spreads": [1], "fast": [2]}, "ids": {"openalex": "W123"},
    "is_retracted": False}
CROSSREF_WORK = {"DOI": "10.1000/XYZ", "title": ["Blast and yield"], "author": [{"given": "Ben", "family": "Lee"}],
                 "issued": {"date-parts": [[2019, 5]]}, "container-title": ["Field Crops"], "URL": "https://doi.org/x",
                 "abstract": "<jats:p>Yield <b>fell</b>.</jats:p>", "is-referenced-by-count": 3}


def live(handler, **kw):
    return LiveScholarly(http=httpx.AsyncClient(transport=httpx.MockTransport(handler)), limiter=MemoryLimiter(),
                         **kw)


def test_openalex_records_are_parsed_and_crossref_fills_in_when_openalex_fails():
    def ok(r):
        assert r.url.host == "api.openalex.org"
        q = parse_qs(r.url.query.decode())
        assert q["search"] == ["rice blast"] and "from_publication_date:2019-01-01" in q["filter"][0]
        assert "open_access.is_oa:true" in q["filter"][0] and "api_key" not in q
        return httpx.Response(200, json={"results": [OPENALEX_WORK] * 2})

    works, queried = run(live(ok).search("rice blast", 2019, None, True, limit=4))
    w = works[0]
    assert queried == ["openalex"] and (w.record_id, w.doi, w.year, w.venue) == ("W123", "10.1000/abc", 2021,
                                                                                  "Plant Disease")
    assert w.abstract == "Blast spreads fast" and w.authors == ["Ana Rao"] and w.open_access is True

    def down(r):
        if r.url.host == "api.openalex.org":
            return httpx.Response(503)
        assert parse_qs(r.url.query.decode())["mailto"] == ["lab@example.org"]
        return httpx.Response(200, json={"message": {"items": [CROSSREF_WORK]}})

    works, queried = run(live(down, mailto="lab@example.org").search("rice blast", limit=4))
    assert queried == ["crossref"] and works[0].abstract == "Yield fell ." and works[0].authors == ["Ben Lee"]

    def dead(r):
        raise httpx.ConnectError("refused")

    from agent_runtime.scholarly.base import ScholarlyUnavailable
    with pytest.raises(ScholarlyUnavailable):
        run(live(dead).search("rice blast"))


def test_openalex_daily_budget_sends_search_to_crossref():
    hosts = []

    def handler(r):
        hosts.append(r.url.host)
        if r.url.host == "api.openalex.org":
            return httpx.Response(200, json={"results": [OPENALEX_WORK]})
        return httpx.Response(200, json={"message": {"items": [CROSSREF_WORK]}})

    s = live(handler, openalex_daily_searches=1)
    run(s.search("first query", limit=2))
    _, queried = run(s.search("second query", limit=2))
    assert queried == ["crossref"] and "api.openalex.org" not in hosts[2:]


def test_doi_lookup_uses_the_registration_agency():
    def handler(r):
        path = r.url.path
        if path.startswith("/doiRA/10.1000/xyz"):
            return httpx.Response(200, json=[{"DOI": "10.1000/xyz", "RA": "Crossref"}])
        if path.startswith("/doiRA/10.5281/zen"):
            return httpx.Response(200, json=[{"DOI": "10.5281/zen", "RA": "DataCite"}])
        if path.startswith("/doiRA/"):
            return httpx.Response(200, json=[{"DOI": "10.1/none", "status": "DOI does not exist"}])
        if r.url.host == "api.crossref.org":
            return httpx.Response(200, json={"message": CROSSREF_WORK | {
                "updated-by": [{"type": "retraction", "DOI": "10.1000/ret"}]}})
        if r.url.host == "api.datacite.org":
            return httpx.Response(200, json={"data": {"id": "10.5281/zen", "attributes": {
                "doi": "10.5281/zen", "titles": [{"title": "Leaf images"}], "creators": [{"name": "Rao, Ana"}],
                "publicationYear": 2022, "publisher": {"name": "Zenodo"}}}})
        return httpx.Response(404)

    s = live(handler)
    registry, work = run(s.by_doi("https://doi.org/10.1000/XYZ"))
    assert registry == "Crossref" and work.retracted is True
    registry, work = run(s.by_doi("10.5281/zen"))
    assert registry == "DataCite" and (work.title, work.venue, work.authors) == ("Leaf images", "Zenodo",
                                                                                ["Rao, Ana"])
    assert run(s.by_doi("10.1/none")) == (None, None)


def test_memory_limiter_waits_for_the_next_window():
    now = [100.2]
    slept = []

    async def sleep(s):
        slept.append(s)
        now[0] += s

    lim = MemoryLimiter(clock=lambda: now[0], sleep=sleep)

    async def three():
        for _ in range(3):
            await lim.acquire("crossref-list", 2)

    run(three())
    assert len(slept) == 1 and abs(slept[0] - 0.8) < 1e-9
    assert run(lim.spend("openalex", 1)) and not run(lim.spend("openalex", 1))


def test_normalisation_helpers_match_the_core():
    assert normalise_doi(" https://dx.doi.org/10.1000/ABC ") == "10.1000/abc"
    assert fingerprint("Résumé: Rice-Blast  (2021)!") == "resume rice blast 2021"
    assert family_name("Rao, Ana") == "rao" and family_name("Ana M. Rao") == "rao"


# ---- verification rules (Ch.24.4) -----------------------------------------------------------------------------

class Stub:
    def __init__(self, registry=None, work=None, error=None, titles=()):
        self.registry, self.work, self.error, self.titles = registry, work, error, list(titles)

    async def by_doi(self, doi):
        if self.error:
            raise self.error
        return self.registry, self.work

    async def by_title(self, title, provider, limit=5):
        return [w for w in self.titles if w.provider == provider]


WORK = Work(provider="crossref", record_id="10.1/a", title="Rice blast in irrigated fields", authors=["Ana Rao"],
            year=2021, doi="10.1/a")


def test_doi_validation_outcomes():
    from agent_runtime.scholarly.base import ScholarlyUnavailable
    ok = run(validate_doi(Stub("Crossref", WORK), "10.1/A", "Rice blast in irrigated fields.", "A. Rao", 2022))
    assert ok.status == "VERIFIED" and ok.registry == "Crossref" and ok.record.title == WORK.title
    wrong = run(validate_doi(Stub("Crossref", WORK), "10.1/a", "Wheat rust", "Ben Lee", 2015))
    assert wrong.status == "MISMATCH" and wrong.mismatches == ["title", "first_author", "year"]
    retracted = Work(**{**WORK.__dict__, "retracted": True})
    assert run(validate_doi(Stub("Crossref", retracted), "10.1/a")).status == "RETRACTED"
    assert run(validate_doi(Stub(None, None), "10.1/a")).status == "NOT_FOUND"
    assert run(validate_doi(Stub(error=ScholarlyUnavailable("down")), "10.1/a")).status == "UNVERIFIED"
    assert run(validate_doi(Stub("mEDRA", None), "10.1/a")).status == "VERIFIED"
    assert run(validate_doi(Stub("mEDRA", None), "10.1/a", "Some title")).status == "UNVERIFIED"


def test_title_lookup_needs_a_confident_match():
    close = Work(provider="openalex", record_id="W1", title="Rice Blast in Irrigated Fields", authors=["Ana Rao"],
                 year=2021)
    far = Work(provider="crossref", record_id="10.2/b", title="Blast", authors=["Z"], year=2000, doi="10.2/b")
    r = run(lookup(Stub(titles=[close, far]), title="Rice blast in irrigated fields", first_author="Rao, A.",
                   year=2021))
    assert r.confident_match and r.records[0].provider_record_id == "W1"
    r = run(lookup(Stub(titles=[close]), title="Rice blast in irrigated fields", first_author="Lee", year=2021))
    assert not r.confident_match


def test_source_verifier_checks_every_candidate():
    fake = FakeScholarly()
    works, _ = run(fake.search("rice blast detection"))
    candidates = [{"provider": w.provider, "title": w.title, "authors": w.authors, "year": w.year, "doi": w.doi}
                  for w in works]
    candidates.append({"provider": "fake", "title": "Unknown real paper", "authors": [], "doi": "10.1234/real"})
    candidates.append({"provider": "openalex", "title": "No DOI at all", "authors": []})
    checks = run(SourceVerifier(fake).check(candidates))
    status = [c["status"] for c in checks]
    assert status[0] == "VERIFIED" and status[7] == "RETRACTED"
    assert status[8] == "UNVERIFIED"        # the fake cannot check a real DOI: unknown, never NOT_FOUND
    assert status[9] == "UNVERIFIED" and [c["candidateIndex"] for c in checks] == list(range(10))


# ---- reference formatting ------------------------------------------------------------------------------------------

ITEM = ReferenceItem(id="r1", title="Rice blast in irrigated fields", authors=["Ana Maria Rao", "Lee, Ben"],
                     year=2021, venue="Plant Disease", volume="105", issue="3", pages="10-20", doi="10.1/a")


def fmt(style, item=ITEM):
    return format_references(ReferenceFormatterInput(style=style, items=[item])).references[0].text


def test_reference_styles():
    assert fmt(CitationStyle.APA) == ("Rao, A. M., & Lee, B. (2021). Rice blast in irrigated fields. Plant Disease, "
                                      "105(3), 10-20. https://doi.org/10.1/a")
    assert fmt(CitationStyle.IEEE) == ('A. M. Rao and B. Lee, "Rice blast in irrigated fields," Plant Disease, '
                                       'vol. 105, no. 3, pp. 10-20, 2021. doi: 10.1/a.')
    assert fmt(CitationStyle.HARVARD).startswith("Rao, A.M. and Lee, B. (2021) 'Rice blast in irrigated fields'")
    assert fmt(CitationStyle.MLA).startswith('Rao, Ana Maria, and Ben Lee. "Rice blast in irrigated fields."')
    assert fmt(CitationStyle.CHICAGO).startswith('Rao, Ana Maria and Ben Lee. 2021. "Rice blast')
    bib = fmt(CitationStyle.BIBTEX)
    assert bib.startswith("@article{rao2021rice,") and "author = {Rao, Ana Maria and Lee, Ben}" in bib
    assert "pages = {10--20}" in bib
    bare = ReferenceItem(id="r2", title="Untitled note", authors=[])
    assert fmt(CitationStyle.APA, bare) == "(n.d.). Untitled note."


# ---- the governing rule ------------------------------------------------------------------------------------------

def record(rid, title, doi=None, year=2021, venue="J", authors=("Ana Rao",), oa=True):
    return {"provider": "openalex", "provider_record_id": rid, "title": title, "authors": list(authors),
            "year": year, "venue": venue, "doi": doi, "url": None, "abstract": "a", "open_access": oa,
            "citation_count": 1, "external_ids": {}}


def candidate(rid, title="typed by the model", **kw):
    return CandidateSource(provider="openalex", provider_record_id=rid, title=title, authors=["Someone"],
                           year=1999, relevance_reason="relevant", **kw)


def test_only_tool_records_survive_with_the_tools_bibliographic_fields():
    tool_records = [{"tool_id": "academic_search", "outcome": "OK", "at": "2026-12-08T10:00:00+00:00",
                     "arguments": {"query": "rice blast", "from_year": 2015, "limit": 20},
                     "data": {"providers_queried": ["openalex", "crossref"], "records": [
                         record("W1", "Blast resistance", doi="10.1/pub", year=2021, venue="Plant Disease"),
                         record("W2", "Blast resistance", doi="10.48550/arxiv.1", year=2020, venue="arXiv"),
                         record("W3", "Old blast survey", year=2001),
                         record("W4", "Closed access study", oa=False, authors=("Ben Lee",)),
                         record("W5", "Another study", authors=("Cy Wu",))]}},
                    {"tool_id": "academic_search", "outcome": "ERROR", "at": "2026-12-08T10:01:00+00:00",
                     "arguments": {"query": "second"}, "data": None}]
    output = ResearchDiscoveryOutput(summary="s", claims=[], limitations=[], search_log=[], candidates=[
        candidate("W2"), candidate("W1"), candidate("W9", "Fabricated paper"), candidate("W3"), candidate("W4"),
        candidate("W5")])
    data = ResearchDiscoveryInput(query="rice blast", from_year=2015, open_access_only=True, max_results=5)
    out, notes = ResearchDiscoveryAgent.__new__(ResearchDiscoveryAgent).verify_tools(output, tool_records, data)
    assert [c.provider_record_id for c in out.candidates] == ["W1", "W5"]
    kept = out.candidates[0]
    assert (kept.title, kept.year, kept.venue, kept.doi, kept.authors) == ("Blast resistance", 2021, "Plant Disease",
                                                                           "10.1/pub", ["Ana Rao"])
    assert kept.access_status == "OPEN" and kept.external_ids == {"openalex": "W1"}
    assert any("no tool returned" in n for n in notes) and any("published version" in n for n in notes)
    assert out.excluded_count == 4 and len(out.exclusion_reasons) == 4
    assert [(e.query, e.provider, e.result_count) for e in out.search_log] == [("rice blast", "openalex+crossref", 5),
                                                                               ("second", "none", 0)]
    assert out.search_log[0].filters == {"from_year": 2015, "limit": 20}


# ---- end to end on the fake providers ----------------------------------------------------------------------------

class NoPassagesCore:
    lexical_only = False

    def __init__(self):
        self.stages = []

    async def search_knowledge(self, spec, queries):
        return []

    async def project_context(self, spec):
        return {"project": {"name": "P", "researchTopic": "rice blast"}}

    async def save_conversation_summary(self, spec, through_seq, summary):
        return True

    async def emit(self, spec, event_type, payload):
        self.stages.append(payload.get("name"))

    async def cancel_requested(self, spec):
        return False


def discovery_engine(scholarly, logs):
    config = next(m.config for m in load_manifests() if m.config.id == "research-discovery")
    agents = AgentRegistry()
    agents.register(ResearchDiscoveryAgent, config)
    engine = ExecutionEngine(agents, build_tool_registry(scholarly), FakeLLMGateway(), NoPassagesCore(),
                             InMemorySaver(), logs.append, sources=SourceVerifier(scholarly))
    spec = ExecutionSpec(execution_id="e1", attempt_no=1, project_id="p1", agent_id="research-discovery",
                         agent_version=config.version, manifest_sha256=config.sha256(),
                         input={"query": "rice blast detection with drones", "from_year": 2018, "max_results": 5},
                         granted_tools={"academic_search": 10, "doi_validator": 30, "web_search": 5},
                         token_budget=150_000, deadline_epoch_s=time.time() + 60)
    return engine, spec


def test_fake_discovery_run_searches_dedupes_limits_and_verifies():
    logs = []
    engine, spec = discovery_engine(FakeScholarly(), logs)
    result = run(engine.run(spec))
    out = result["output"]
    assert result["status"] == "COMPLETED"
    assert [r["tool_id"] for r in logs] == ["academic_search"] and logs[0]["outcome"] == "OK"
    cands = out["candidates"]
    assert len(cands) == 5 and all(c["year"] >= 2018 for c in cands)
    assert not any("FakeRxiv" in (c["venue"] or "") for c in cands)          # preprint merged into its journal twin
    assert out["search_log"][0]["query"] == "rice blast detection with drones"
    assert out["search_log"][0]["provider"] == "fake" and out["excluded_count"] >= 3
    checks = result["source_checks"]
    assert [c["candidateIndex"] for c in checks] == list(range(5))
    assert {c["status"] for c in checks} == {"VERIFIED"}


def test_knowledge_search_tool_is_bound_to_the_attempt():
    seen = []

    async def search(query, document_ids, chunk_types, limit):
        seen.append((query, document_ids, chunk_types, limit))
        return [Passage(chunk_id="c1", document_id="d1", title="T", page_start=1, text="x")], ["d9"]

    registry = build_tool_registry(FakeScholarly()).with_tools(knowledge_tool(search))
    spec = ExecutionSpec(execution_id="e1", attempt_no=1, project_id="p1", agent_id="a", agent_version="1",
                         manifest_sha256="x", input={}, granted_tools={"knowledge_search": 2}, token_budget=1,
                         deadline_epoch_s=time.time() + 60)
    gateway = ToolGateway(registry, {"knowledge_search": 5}, spec, {}, lambda r: None)
    r = run(gateway.invoke("1", "knowledge_search", {"query": "rice", "document_ids": ["d1"]}))
    assert r["outcome"] == "OK" and r["data"]["omitted_documents"] == ["d9"]
    assert seen == [("rice", ["d1"], ["TEXT", "TABLE", "ABSTRACT"], 20)]
    assert json.dumps(r)
