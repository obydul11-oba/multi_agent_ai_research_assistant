"""Tool adapters (blueprint Ch.16.2): the code behind the catalog's Phase 4 tools.

academic_search, citation_lookup, doi_validator and reference_formatter are shared by all executions;
knowledge_search, pdf_reader and pdf_table_extractor are bound to one attempt (they call the Core with that attempt's
grant, so they only see the execution's project and selected documents). web_search stays without an adapter until a
provider is chosen (open decision O-3), so the gateway denies it.

pdf_reader marks where each stored passage starts with ``[[chunk:<id>]]`` so the model can cite what it read;
:func:`citable_passages` turns the passages a tool returned into evidence the engine accepts.
"""
import asyncio
import re
from collections.abc import Awaitable, Callable
from typing import Any

from agent_runtime.schemas.common import Passage
from agent_runtime.tools import charts, stats
from agent_runtime.tools.catalog import (TOOLS_BY_ID, AcademicSearchInput, AcademicSearchOutput, CitationLookupInput,
                                         CitationLookupOutput, DataVisualizationInput, DataVisualizationOutput,
                                         DatasetSearchInput, DatasetSearchOutput, DoiValidatorInput,
                                         DoiValidatorOutput, StatisticalComputeInput, StatisticalComputeOutput,
                                         ExtractedTable, KnowledgeSearchInput, KnowledgeSearchOutput, PageText,
                                         PdfReaderInput, PdfReaderOutput, PdfTableInput, PdfTableOutput,
                                         ReferenceFormatterInput, ReferenceFormatterOutput)
from agent_runtime.tools.citations import lookup, to_bib, validate_doi
from agent_runtime.tools.formatting import format_references
from agent_runtime.tools.registry import Tool, ToolContext, ToolRegistry

#: (query, document_ids, chunk_types, limit) -> (passages, omitted document ids)
KnowledgeSearch = Callable[[str, list[str], list[str], int], Awaitable[tuple[list[Passage], list[str]]]]
#: (document_id, page_from, page_to, chunk_types) -> (title, passages in reading order)
DocumentRead = Callable[[str, int | None, int | None, list[str] | None], Awaitable[tuple[str, list[Passage]]]]

#: data_file_id -> the run's data file (profile and text); the Core refuses any other file.
DataFileRead = Callable[[str], Awaitable[stats.DataFile]]

#: pdf_reader returns at most this many characters of page text (about 10,000 tokens, Ch.8.2 tool results).
READER_MAX_CHARS = 40_000
MARKER = re.compile(r"\[\[chunk:([0-9A-Za-z-]{1,64})\]\] ?")
_CAPTION = re.compile(r"^\s*(table|tab\.)\s*[\w.-]*", re.I)


def _tool(tool_id: str, handler) -> Tool:
    spec = TOOLS_BY_ID[tool_id]
    return Tool(tool_id, spec.description, spec.input_model, spec.output_model, handler, spec.timeout_ms / 1000)


def scholarly_tools(scholarly) -> list[Tool]:
    async def academic_search(ctx: ToolContext, a: AcademicSearchInput) -> AcademicSearchOutput:
        works, queried = await scholarly.search(a.query, a.from_year, a.to_year, a.open_access_only, a.limit)
        return AcademicSearchOutput(records=[to_bib(w) for w in works], providers_queried=queried, total=len(works))

    async def citation_lookup(ctx: ToolContext, a: CitationLookupInput) -> CitationLookupOutput:
        return await lookup(scholarly, a.doi, a.title, a.first_author, a.year)

    async def doi_validator(ctx: ToolContext, a: DoiValidatorInput) -> DoiValidatorOutput:
        return await validate_doi(scholarly, a.doi, a.expected_title, a.expected_first_author, a.expected_year)

    async def reference_formatter(ctx: ToolContext, a: ReferenceFormatterInput) -> ReferenceFormatterOutput:
        return format_references(a)

    return [_tool("academic_search", academic_search), _tool("citation_lookup", citation_lookup),
            _tool("doi_validator", doi_validator), _tool("reference_formatter", reference_formatter)]


def knowledge_tool(search: KnowledgeSearch) -> Tool:
    async def knowledge_search(ctx: ToolContext, a: KnowledgeSearchInput) -> KnowledgeSearchOutput:
        passages, omitted = await search(a.query, a.document_ids, list(a.chunk_types), a.limit)
        return KnowledgeSearchOutput(passages=passages, omitted_documents=omitted)

    return _tool("knowledge_search", knowledge_search)


def document_tools(read: DocumentRead) -> list[Tool]:
    async def pdf_reader(ctx: ToolContext, a: PdfReaderInput) -> PdfReaderOutput:
        title, chunks = await read(a.document_id, a.page_start, a.page_end, None)
        pages: dict[int, list[str]] = {}
        used, truncated = 0, False
        for c in chunks:
            piece = f"[[chunk:{c.chunk_id}]] {c.text}"
            if used + len(piece) > READER_MAX_CHARS:
                truncated = True
                break
            pages.setdefault(max(c.page_start, a.page_start), []).append(piece)
            used += len(piece)
        return PdfReaderOutput(document_id=a.document_id, title=title, truncated=truncated,
                               pages=[PageText(page=p, text="\n\n".join(t)) for p, t in sorted(pages.items())])

    async def pdf_table_extractor(ctx: ToolContext, a: PdfTableInput) -> PdfTableOutput:
        _, chunks = await read(a.document_id, a.page, a.page, ["TABLE"])
        tables = []
        for c in chunks:
            first = c.text.strip().split("\n", 1)[0]
            tables.append(ExtractedTable(chunk_id=c.chunk_id, page=c.page_start, markdown=c.text,
                                         caption=first[:300] if _CAPTION.match(first) else None))
        return PdfTableOutput(document_id=a.document_id, tables=tables)

    return [_tool("pdf_reader", pdf_reader), _tool("pdf_table_extractor", pdf_table_extractor)]


def data_tools(read: DataFileRead) -> list[Tool]:
    """statistical_compute and data_visualization for one attempt; the file is fetched once and kept."""
    cache: dict[str, stats.DataFile] = {}

    async def load(data_file_id: str | None) -> stats.DataFile | None:
        if not data_file_id:
            return None
        if data_file_id not in cache:
            cache[data_file_id] = await read(data_file_id)
        return cache[data_file_id]

    async def statistical_compute(ctx: ToolContext, a: StatisticalComputeInput) -> StatisticalComputeOutput:
        data = await load(a.data_file_id)
        result, warnings = await asyncio.to_thread(stats.compute, a.function, data, a.columns, a.parameters)
        return StatisticalComputeOutput(function=a.function, result=result, warnings=warnings)

    async def data_visualization(ctx: ToolContext, a: DataVisualizationInput) -> DataVisualizationOutput:
        data = await load(a.data_file_id)
        valid, spec, errors = await asyncio.to_thread(charts.build, a.spec, data)
        return DataVisualizationOutput(valid=valid, spec=spec, errors=errors)

    return [_tool("statistical_compute", statistical_compute), _tool("data_visualization", data_visualization)]


def dataset_tool(source) -> Tool:
    async def dataset_search(ctx: ToolContext, a: DatasetSearchInput) -> DatasetSearchOutput:
        records, queried, failed = await source.search(a.query, a.modality, a.licence, a.limit)
        return DatasetSearchOutput(datasets=records, repositories_queried=queried, repositories_failed=failed)

    return _tool("dataset_search", dataset_search)


def citable_passages(tool_id: str, data: Any) -> list[Passage]:
    """Passages a successful tool call put in front of the model, so quotes from them can be located (Ch.24.1)."""
    if not isinstance(data, dict):
        return []
    try:
        if tool_id == "knowledge_search":
            return [Passage.model_validate(p) for p in data.get("passages", [])]
        if tool_id == "pdf_table_extractor":
            return [Passage(chunk_id=t["chunk_id"], document_id=data["document_id"], title="", page_start=t["page"],
                            text=t["markdown"], chunk_type="TABLE") for t in data.get("tables", [])]
        if tool_id == "pdf_reader":
            out = []
            for page in data.get("pages", []):
                parts = MARKER.split(page["text"])
                for chunk_id, text in zip(parts[1::2], parts[2::2], strict=False):
                    out.append(Passage(chunk_id=chunk_id, document_id=data["document_id"],
                                       title=data.get("title", ""), page_start=page["page"], text=text.strip()))
            return out
    except (KeyError, TypeError, ValueError):
        return []
    return []


def build_tool_registry(scholarly, datasets=None) -> ToolRegistry:
    registry = ToolRegistry()
    for tool in scholarly_tools(scholarly):
        registry.register(tool)
    if datasets is not None:
        registry.register(dataset_tool(datasets))
    return registry
