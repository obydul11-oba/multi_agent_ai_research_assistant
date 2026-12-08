"""What a PDF parser produces (blueprint Ch.22.1 "Extraction"). Saved to object storage as the raw extraction, so a
retry can skip parsing; cleaning and chunking always start from it."""
from enum import StrEnum

from pydantic import Field

from agent_runtime.schemas.common import Strict


class BlockKind(StrEnum):
    TITLE = "TITLE"
    HEADING = "HEADING"
    TEXT = "TEXT"
    TABLE = "TABLE"            # text holds a Markdown rendering of the cells
    CAPTION = "CAPTION"
    HEADER_FOOTER = "HEADER_FOOTER"
    FOOTNOTE = "FOOTNOTE"


class Block(Strict):
    kind: BlockKind
    text: str
    page: int = Field(ge=1)
    level: int | None = None           # heading depth, 1 = top
    caption: str | None = None         # tables: their caption, when the parser links it


class PageInfo(Strict):
    number: int = Field(ge=1)
    chars: int = Field(ge=0)           # extracted characters; near zero on a scanned page
    images: int = Field(default=0, ge=0)


class ParsedDocument(Strict):
    parser: str
    parser_version: str
    page_count: int = Field(ge=0)
    pages: list[PageInfo]
    blocks: list[Block]
    info: dict[str, str] = Field(default_factory=dict)   # PDF document information (Title, Author, ...)
    warnings: list[str] = Field(default_factory=list)


class PdfInspection(Strict):
    """Validation facts read before parsing (Ch.22.1 "Validation")."""
    page_count: int
    encrypted: bool                   # needs a password to read (owner-only restrictions do not count)
