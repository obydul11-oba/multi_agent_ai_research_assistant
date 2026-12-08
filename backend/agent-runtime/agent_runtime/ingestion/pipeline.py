"""From a parsed document to chunks, metadata and a quality report (Ch.22.1 "Cleaning" to "Chunking"). Pure: no I/O,
so it runs the same on the first attempt and on a retry that loaded the saved extraction."""
from dataclasses import dataclass

from agent_runtime.ingestion import chunker, metadata
from agent_runtime.ingestion.chunker import Chunk
from agent_runtime.ingestion.clean import clean
from agent_runtime.schemas.ingestion import BlockKind, ParsedDocument

#: Below this many characters a page counts as having no extractable text (scanned; OCR is not enabled, Ch.22.1).
LOW_TEXT_CHARS = 50
PIPELINE_VERSION = "ingest-1"


@dataclass
class Processed:
    chunks: list[Chunk]
    metadata: dict
    warnings: list[str]
    quality: dict
    outcome: str            # READY or PARTIAL


def process(doc: ParsedDocument) -> Processed:
    blocks, cleaning = clean(doc)
    warnings = list(doc.warnings)
    empty = [p.number for p in doc.pages if p.chars < LOW_TEXT_CHARS]
    if empty:
        n = len(empty)
        warnings.append(f"{n} page{'s' if n != 1 else ''} {'have' if n != 1 else 'has'} no extractable text "
                        "(scanned pages are not read: OCR is not enabled)")
    chunks = chunker.chunk(blocks, doc.parser)
    meta = metadata.extract(doc, blocks)
    counts: dict[str, int] = {}
    for c in chunks:
        counts[c.chunk_type] = counts.get(c.chunk_type, 0) + 1
    quality = {
        "parser": doc.parser, "parserVersion": doc.parser_version, "pages": doc.page_count,
        "pagesWithoutText": empty, "blocks": len(blocks),
        "headings": sum(1 for b in blocks if b.kind is BlockKind.HEADING),
        "tables": sum(1 for b in blocks if b.kind is BlockKind.TABLE),
        "chunkTypes": counts, "cleaning": cleaning.as_dict(), "pipelineVersion": PIPELINE_VERSION,
    }
    # Degraded extraction (fallback parser, pages without text) is usable but PARTIAL (Ch.22.1 failure handling).
    outcome = "PARTIAL" if warnings else "READY"
    return Processed(chunks, meta, warnings, quality, outcome)
