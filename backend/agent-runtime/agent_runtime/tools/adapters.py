"""Tool adapters (blueprint Ch.16.2): the code behind the catalog's Phase 4 tools.

academic_search, citation_lookup, doi_validator and reference_formatter are shared by all executions;
knowledge_search is bound to one attempt (it calls the Core with that attempt's grant). web_search stays without an
adapter until a provider is chosen (open decision O-3), so the gateway denies it.
"""
from collections.abc import Awaitable, Callable

from agent_runtime.schemas.common import Passage
from agent_runtime.tools.catalog import (TOOLS_BY_ID, AcademicSearchInput, AcademicSearchOutput, CitationLookupInput,
                                         CitationLookupOutput, DoiValidatorInput, DoiValidatorOutput,
                                         KnowledgeSearchInput, KnowledgeSearchOutput, ReferenceFormatterInput,
                                         ReferenceFormatterOutput)
from agent_runtime.tools.citations import lookup, to_bib, validate_doi
from agent_runtime.tools.formatting import format_references
from agent_runtime.tools.registry import Tool, ToolContext, ToolRegistry

#: (query, document_ids, chunk_types, limit) -> (passages, omitted document ids)
KnowledgeSearch = Callable[[str, list[str], list[str], int], Awaitable[tuple[list[Passage], list[str]]]]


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


def build_tool_registry(scholarly) -> ToolRegistry:
    registry = ToolRegistry()
    for tool in scholarly_tools(scholarly):
        registry.register(tool)
    return registry
