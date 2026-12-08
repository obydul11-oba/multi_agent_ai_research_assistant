"""Light fallback parser on pypdf (Ch.22.2 "pypdf or pdfminer: light fallback; weak layout and tables").

Text per page in reading order as pypdf sees it; paragraphs from blank lines and short final lines; headings from
numbering and the usual section names; captions from "Figure n" / "Table n"; lines repeated at the top or bottom of
most pages are marked as running headers and footers. No tables: they arrive as text.
"""
import re
from collections import Counter
from importlib.metadata import version

from pypdf import PdfReader
from pypdf import PasswordType

from agent_runtime.schemas.ingestion import Block, BlockKind, PageInfo, ParsedDocument, PdfInspection

NAMED_SECTIONS = re.compile(
    r"^(abstract|introduction|background|related work|literature review|method(s|ology)?|materials and methods|"
    r"experiments?|experimental (setup|results)|results( and discussion)?|evaluation|discussion|limitations|"
    r"future work|conclusions?( and future work)?|acknowledge?ments?|references|bibliography|appendix( [a-z])?)"
    r"[.:]?$", re.IGNORECASE)
NUMBERED = re.compile(r"^(?P<num>(\d+|[IVX]+)(\.\d+)*)\.?\s+(?P<title>[A-Z][^.!?]{1,90})$")
CAPTION = re.compile(r"^(fig(ure)?\.?|table)\s*\d+[.:]", re.IGNORECASE)
_DIGITS = re.compile(r"\d+")


def inspect(path: str) -> PdfInspection:
    reader = PdfReader(path)
    encrypted = False
    if reader.is_encrypted:
        try:
            encrypted = reader.decrypt("") == PasswordType.NOT_DECRYPTED   # owner-only restrictions still open
        except Exception:
            encrypted = True
    return PdfInspection(page_count=0 if encrypted else len(reader.pages), encrypted=encrypted)


def parse(path: str) -> ParsedDocument:
    reader = PdfReader(path)
    if reader.is_encrypted:
        reader.decrypt("")
    page_lines: list[list[str]] = []
    pages: list[PageInfo] = []
    for i, page in enumerate(reader.pages, start=1):
        text = page.extract_text() or ""
        lines = [ln.rstrip() for ln in text.splitlines()]
        page_lines.append(lines)
        try:
            images = len(page.images)
        except Exception:
            images = 0
        pages.append(PageInfo(number=i, chars=len(text.strip()), images=images))

    running = _running_lines(page_lines)
    blocks: list[Block] = []
    for number, lines in enumerate(page_lines, start=1):
        blocks.extend(_blocks(number, lines, running))
    return ParsedDocument(parser="pypdf", parser_version=version("pypdf"), page_count=len(pages), pages=pages,
                          blocks=blocks, info=document_info(reader))


def document_info(source) -> dict[str, str]:
    """Title, Author and Subject from the PDF's document information (a path or an open reader)."""
    reader = source if isinstance(source, PdfReader) else PdfReader(source)
    info = {}
    try:
        if reader.is_encrypted:
            reader.decrypt("")
        meta = reader.metadata
    except Exception:
        return info
    if meta:
        for key in ("title", "author", "subject"):
            value = getattr(meta, key, None)
            if isinstance(value, str) and value.strip():
                info[key.capitalize()] = value.strip()[:500]
    return info


def _key(line: str) -> str:
    return _DIGITS.sub("#", line.strip().lower())


def _running_lines(page_lines: list[list[str]]) -> set[str]:
    """Normalised lines that open or close at least half the pages (and three or more): headers and footers."""
    if len(page_lines) < 3:
        return set()
    counts: Counter[str] = Counter()
    for lines in page_lines:
        counts.update({_key(ln) for ln in _edges(lines) if _heading(ln.strip()) is None})
    need = max(3, (len(page_lines) + 1) // 2)
    return {k for k, n in counts.items() if n >= need and k}


def _edges(lines: list[str]) -> list[str]:
    """The first two and last two non-blank lines of a page: where running headers and footers sit."""
    text = [ln for ln in lines if ln.strip()]
    return text[:2] + text[-2:]


def _blocks(page: int, lines: list[str], running: set[str]) -> list[Block]:
    out: list[Block] = []
    nonblank = [i for i, ln in enumerate(lines) if ln.strip()]
    edge = set(nonblank[:2] + nonblank[-2:])
    para: list[str] = []
    widths = sorted(len(ln) for ln in lines if ln.strip())
    typical = widths[int(len(widths) * 0.8)] if widths else 80

    def flush():
        if para:
            text = "\n".join(para).strip()
            kind = BlockKind.CAPTION if CAPTION.match(text) else BlockKind.TEXT
            out.append(Block(kind=kind, text=text, page=page))
            para.clear()

    for index, raw in enumerate(lines):
        line = raw.strip()
        if not line:
            flush()
            continue
        if index in edge and _key(line) in running and _heading(line) is None:
            flush()
            out.append(Block(kind=BlockKind.HEADER_FOOTER, text=line, page=page))
            continue
        heading = _heading(line)
        if heading is not None:
            flush()
            out.append(Block(kind=BlockKind.HEADING, text=line, page=page, level=heading))
            continue
        if CAPTION.match(line):
            flush()
        para.append(line)
        if line.endswith((".", "!", "?", ":")) and len(line) < 0.7 * typical:
            flush()   # a short closing line ends the paragraph
    flush()
    return out


def _heading(line: str) -> int | None:
    if len(line) > 100:
        return None
    if NAMED_SECTIONS.match(line):
        return 1
    m = NUMBERED.match(line)
    if m and not m.group("title").endswith(","):
        return m.group("num").count(".") + 1
    return None
