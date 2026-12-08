"""Tool catalog: metadata and input/output schemas of every platform tool (blueprint Ch.16.1-16.2, Ch.16.7).

This is the published contract. Adapters (the code that runs a tool) are registered in the runtime's ToolRegistry in
the unit that implements them; the ToolGateway denies a granted tool that has no adapter (Ch.16.6).
No tool accepts a raw URL, file path, SQL or code (ADR-009).
"""
from dataclasses import dataclass
from enum import StrEnum
from typing import Any, Literal

from pydantic import BaseModel, Field, model_validator

from agent_runtime.schemas.common import Passage, Strict


class SideEffect(StrEnum):
    READ_PROJECT = "READ_PROJECT"
    READ_EXTERNAL = "READ_EXTERNAL"
    COMPUTE = "COMPUTE"
    WRITE_ARTIFACT = "WRITE_ARTIFACT"


# ---------------------------------------------------------------- shared record shapes

class BibRecord(Strict):
    provider: str
    provider_record_id: str
    title: str
    authors: list[str] = Field(default_factory=list)
    year: int | None = None
    venue: str | None = None
    doi: str | None = None
    url: str | None = None
    abstract: str | None = None
    open_access: bool | None = None
    citation_count: int | None = None
    external_ids: dict[str, str] = Field(default_factory=dict)


# ---------------------------------------------------------------- academic_search

class AcademicSearchInput(Strict):
    query: str = Field(min_length=3, max_length=300)
    from_year: int | None = Field(default=None, ge=1900, le=2100)
    to_year: int | None = Field(default=None, ge=1900, le=2100)
    open_access_only: bool = False
    limit: int = Field(default=20, ge=1, le=50)


class AcademicSearchOutput(Strict):
    records: list[BibRecord]
    providers_queried: list[str]
    total: int = Field(ge=0)


# ---------------------------------------------------------------- web_search (disabled until O-3 is decided)

class WebSearchInput(Strict):
    query: str = Field(min_length=3, max_length=300)
    limit: int = Field(default=10, ge=1, le=20)


class WebResult(Strict):
    title: str
    snippet: str
    url: str
    domain: str


class WebSearchOutput(Strict):
    results: list[WebResult]


# ---------------------------------------------------------------- pdf_reader / pdf_table_extractor

class PdfReaderInput(Strict):
    document_id: str
    page_start: int = Field(ge=1)
    page_end: int = Field(ge=1)

    @model_validator(mode="after")
    def _range(self):
        if self.page_end < self.page_start or self.page_end - self.page_start > 9:
            raise ValueError("page range must be ascending and at most 10 pages")
        return self


class PageText(Strict):
    page: int
    text: str


class PdfReaderOutput(Strict):
    document_id: str
    title: str
    pages: list[PageText]
    truncated: bool = False


class PdfTableInput(Strict):
    document_id: str
    page: int | None = Field(default=None, ge=1)


class ExtractedTable(Strict):
    chunk_id: str
    page: int
    caption: str | None = None
    markdown: str


class PdfTableOutput(Strict):
    document_id: str
    tables: list[ExtractedTable]


# ---------------------------------------------------------------- knowledge_search

ChunkType = Literal["TEXT", "TABLE", "ABSTRACT", "CAPTION", "REFERENCE"]


class KnowledgeSearchInput(Strict):
    query: str = Field(min_length=2, max_length=500)
    document_ids: list[str] = Field(default_factory=list, max_length=30)
    chunk_types: list[ChunkType] = Field(default_factory=lambda: ["TEXT", "TABLE", "ABSTRACT"])
    limit: int = Field(default=20, ge=1, le=40)


class KnowledgeSearchOutput(Strict):
    passages: list[Passage]
    omitted_documents: list[str] = Field(default_factory=list)


# ---------------------------------------------------------------- citation_lookup / doi_validator

DOI_PATTERN = r"^10\.\d{4,9}/\S+$"


class CitationLookupInput(Strict):
    doi: str | None = Field(default=None, pattern=DOI_PATTERN, max_length=300)
    title: str | None = Field(default=None, min_length=3, max_length=500)
    first_author: str | None = Field(default=None, max_length=200)
    year: int | None = Field(default=None, ge=1900, le=2100)

    @model_validator(mode="after")
    def _doi_or_title(self):
        if not self.doi and not self.title:
            raise ValueError("either doi or title is required")
        return self


class CitationLookupOutput(Strict):
    records: list[BibRecord]
    confident_match: bool


class VerificationStatus(StrEnum):
    VERIFIED = "VERIFIED"
    MISMATCH = "MISMATCH"
    NOT_FOUND = "NOT_FOUND"
    RETRACTED = "RETRACTED"
    UNVERIFIED = "UNVERIFIED"  # e.g. network failure: never NOT_FOUND (Ch.24.4)


class DoiValidatorInput(Strict):
    doi: str = Field(pattern=DOI_PATTERN, max_length=300)
    expected_title: str | None = Field(default=None, max_length=500)
    expected_first_author: str | None = Field(default=None, max_length=200)
    expected_year: int | None = Field(default=None, ge=1900, le=2100)


class DoiValidatorOutput(Strict):
    doi: str
    status: VerificationStatus
    registry: str | None = None  # Crossref, DataCite, ...
    record: BibRecord | None = None
    mismatches: list[str] = Field(default_factory=list)


# ---------------------------------------------------------------- reference_formatter

class CitationStyle(StrEnum):
    APA = "apa"
    IEEE = "ieee"
    BIBTEX = "bibtex"
    HARVARD = "harvard"
    MLA = "mla"
    CHICAGO = "chicago"


class ReferenceItem(Strict):
    id: str
    type: Literal["article", "book", "chapter", "conference", "dataset", "preprint", "thesis", "web", "other"] = "article"
    title: str
    authors: list[str] = Field(default_factory=list)
    year: int | None = None
    venue: str | None = None
    volume: str | None = None
    issue: str | None = None
    pages: str | None = None
    doi: str | None = None
    url: str | None = None


class ReferenceFormatterInput(Strict):
    style: CitationStyle
    items: list[ReferenceItem] = Field(min_length=1, max_length=200)


class FormattedReference(Strict):
    id: str
    text: str


class ReferenceFormatterOutput(Strict):
    style: CitationStyle
    references: list[FormattedReference]


# ---------------------------------------------------------------- dataset_search

class DatasetSearchInput(Strict):
    query: str = Field(min_length=3, max_length=300)
    modality: str | None = Field(default=None, max_length=50)
    licence: str | None = Field(default=None, max_length=100)
    limit: int = Field(default=20, ge=1, le=50)


class DatasetRecord(Strict):
    repository: str
    identifier: str
    name: str
    description: str | None = None
    url: str | None = None
    licence: str | None = None  # as stated by the repository, else null
    size: str | None = None
    modality: str | None = None
    access_conditions: str | None = None  # e.g. open, restricted, embargoed, gated; as stated, else null


class DatasetSearchOutput(Strict):
    datasets: list[DatasetRecord]
    repositories_queried: list[str]
    repositories_failed: list[str] = Field(default_factory=list)


# ---------------------------------------------------------------- statistical_compute

StatFunction = Literal[
    "descriptive", "shapiro_wilk", "levene",
    "t_test_independent", "welch_t_test", "t_test_paired", "mann_whitney_u", "wilcoxon_signed_rank",
    "one_way_anova", "kruskal_wallis", "chi_square_independence", "fisher_exact",
    "pearson_correlation", "spearman_correlation", "linear_regression", "logistic_regression",
    "power_t_test", "sample_size_t_test", "multiple_comparison_correction",
]


class StatisticalComputeInput(Strict):
    """Fixed, parameterised functions only: the model picks one and passes columns or numbers, never code."""
    function: StatFunction
    data_file_id: str | None = None
    columns: list[str] = Field(default_factory=list, max_length=20)
    parameters: dict[str, float | int | str | bool | list[float]] = Field(default_factory=dict)


class StatisticalComputeOutput(Strict):
    function: StatFunction
    result: dict[str, Any]
    warnings: list[str] = Field(default_factory=list)


# ---------------------------------------------------------------- data_visualization

class DataVisualizationInput(Strict):
    spec: dict[str, Any]  # Vega-Lite; remote data URLs are rejected by the adapter
    data_file_id: str | None = None


class DataVisualizationOutput(Strict):
    valid: bool
    spec: dict[str, Any]   # when valid: Vega-Lite with the data inlined by the platform
    errors: list[str] = Field(default_factory=list)


# ---------------------------------------------------------------- catalog

@dataclass(frozen=True)
class ToolSpec:
    id: str
    name: str
    description: str
    side_effect: SideEffect
    input_model: type[BaseModel]
    output_model: type[BaseModel]
    timeout_ms: int
    rate_limit_per_min: int
    phase: int
    enabled: bool = True
    version: str = "1.0.0"


TOOLS: tuple[ToolSpec, ...] = (
    ToolSpec("academic_search", "Academic search", "Search scholarly works. Returns records from providers only.",
             SideEffect.READ_EXTERNAL, AcademicSearchInput, AcademicSearchOutput, 20_000, 60, 4),
    ToolSpec("web_search", "Web search", "Search the web; snippets only. Disabled until a provider is chosen (O-3).",
             SideEffect.READ_EXTERNAL, WebSearchInput, WebSearchOutput, 15_000, 30, 7, enabled=False),
    ToolSpec("pdf_reader", "PDF reader", "Read up to 10 pages of a project document's extracted text.",
             SideEffect.READ_PROJECT, PdfReaderInput, PdfReaderOutput, 10_000, 120, 5),
    ToolSpec("pdf_table_extractor", "PDF table extractor", "Return tables extracted from a project document.",
             SideEffect.READ_PROJECT, PdfTableInput, PdfTableOutput, 10_000, 120, 5),
    ToolSpec("knowledge_search", "Knowledge search", "Hybrid search over the project's documents and knowledge.",
             SideEffect.READ_PROJECT, KnowledgeSearchInput, KnowledgeSearchOutput, 10_000, 120, 4),
    ToolSpec("citation_lookup", "Citation lookup", "Resolve a bibliographic record by DOI or title.",
             SideEffect.READ_EXTERNAL, CitationLookupInput, CitationLookupOutput, 10_000, 120, 4),
    ToolSpec("doi_validator", "DOI validator", "Check that a DOI exists, matches metadata, and is not retracted.",
             SideEffect.READ_EXTERNAL, DoiValidatorInput, DoiValidatorOutput, 10_000, 120, 4),
    ToolSpec("reference_formatter", "Reference formatter", "Format references in APA, IEEE, BibTeX and others.",
             SideEffect.COMPUTE, ReferenceFormatterInput, ReferenceFormatterOutput, 5_000, 300, 4),
    ToolSpec("dataset_search", "Dataset search", "Search dataset repositories (DataCite, Zenodo, Hugging Face Hub).",
             SideEffect.READ_EXTERNAL, DatasetSearchInput, DatasetSearchOutput, 20_000, 60, 7, version="1.1.0"),
    ToolSpec("statistical_compute", "Statistical compute",
             "Run a fixed, parameterised statistical function on columns of the run's data file, or on numbers in"
             " parameters (a, b; p_values; effect_size, n, power, alpha). Columns: [value, group] for group"
             " comparisons, [x, y] for paired data and correlations, [outcome, predictors...] for regressions.",
             SideEffect.COMPUTE, StatisticalComputeInput, StatisticalComputeOutput, 30_000, 120, 7, version="1.1.0"),
    ToolSpec("data_visualization", "Data visualisation",
             "Validate a Vega-Lite chart (bar, line, point or boxplot; x, y and colour bound to columns of the data"
             " file, optional aggregate) and fill in its data from the file.",
             SideEffect.COMPUTE, DataVisualizationInput, DataVisualizationOutput, 10_000, 120, 7, version="1.1.0"),
)

TOOLS_BY_ID: dict[str, ToolSpec] = {t.id: t for t in TOOLS}
