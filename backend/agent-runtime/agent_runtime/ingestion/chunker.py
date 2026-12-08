"""Chunking (Ch.22.3). Body text is split on section, then paragraph, then sentence, into chunks of 400-600 tokens
with 60 tokens of overlap inside a section; the abstract is one chunk; a table is one chunk with its caption and
header row, repeated when it must be split; a figure caption is its own chunk; references become REFERENCE chunks,
which retrieval excludes by default. Chunks keep page numbers and the section path. Deterministic: the same blocks
always give the same chunks and ordinals, so a retry can resume by ordinal.

Tokens are counted as words and punctuation marks (``\\w+`` or one symbol), close to sub-word counts for English
prose and independent of the embedding model.
"""
import re
from dataclasses import dataclass, field

from agent_runtime.schemas.ingestion import Block, BlockKind

TARGET_MIN, TARGET_MAX, OVERLAP = 400, 600, 60
MAX_CHARS = 19_000   # the Core accepts 20,000
_TOKEN = re.compile(r"\w+|[^\w\s]")
_ABBREV = re.compile(r"(\bet al|\bfig|\bfigs|\beq|\beqs|\bref|\brefs|\bi\.e|\be\.g|\bvs|\bno|\bvol|\bpp|\bdr|\bcf|"
                     r"\bapprox|\bsec|\bresp|\b[A-Z])\.$", re.IGNORECASE)
_SENTENCE_END = re.compile(r"(?<=[.!?])\s+(?=[\"'(\[]?[A-Z0-9])")
REFERENCE_HEADINGS = {"references", "bibliography", "works cited", "literature cited"}
ABSTRACT_HEADINGS = {"abstract", "summary"}


def tokens(text: str) -> int:
    return len(_TOKEN.findall(text))


@dataclass
class Chunk:
    ordinal: int
    chunk_type: str
    section_path: str | None
    page_start: int
    page_end: int
    content: str
    token_count: int
    locator: dict = field(default_factory=dict)


@dataclass
class _Unit:
    text: str
    page: int
    tokens: int
    paragraph_end: bool
    overlap: bool = False      # repeated from the previous chunk


def sentences(text: str) -> list[str]:
    parts, out = _SENTENCE_END.split(text), []
    for p in parts:
        if out and _ABBREV.search(out[-1]):
            out[-1] = f"{out[-1]} {p}"   # "et al. 2020", "Fig. 3": not a sentence end
        else:
            out.append(p)
    return [s.strip() for s in out if s.strip()]


def _hard_split(text: str, limit: int) -> list[str]:
    words, pieces, cur, n = text.split(), [], [], 0
    for w in words:
        t = tokens(w)
        if cur and n + t > limit:
            pieces.append(" ".join(cur))
            cur, n = [], 0
        cur.append(w)
        n += t
    if cur:
        pieces.append(" ".join(cur))
    return pieces


class Chunker:
    def __init__(self, parser: str = ""):
        self.parser = parser
        self.chunks: list[Chunk] = []
        self._path: list[tuple[int, str]] = []
        self._mode = "BODY"            # BODY | ABSTRACT | REFERENCE
        self._units: list[_Unit] = []  # pending body text of the current section
        self._abstract: list[Block] = []

    # ---- public -----------------------------------------------------------------------------------------------

    def run(self, blocks: list[Block]) -> list[Chunk]:
        for b in blocks:
            if b.kind in (BlockKind.HEADING, BlockKind.TITLE):
                self._heading(b)
            elif b.kind is BlockKind.TABLE:
                self._table(b)
            elif b.kind is BlockKind.CAPTION:
                self._emit("CAPTION", b.text, b.page, b.page)
            elif self._mode == "ABSTRACT":
                self._abstract.append(b)
            elif self._mode == "REFERENCE":
                self._reference(b)
            else:
                self._body(b)
        self._close_section()
        return self.chunks

    # ---- sections ---------------------------------------------------------------------------------------------

    @property
    def section(self) -> str | None:
        return " > ".join(t for _, t in self._path) or None

    def _heading(self, b: Block) -> None:
        self._close_section()
        if b.kind is BlockKind.TITLE:
            return
        level = b.level or 1
        while self._path and self._path[-1][0] >= level:
            self._path.pop()
        self._path.append((level, b.text[:200]))
        name = re.sub(r"^[\dIVX.]+\s*", "", b.text).strip().rstrip(".:").lower()
        if name in ABSTRACT_HEADINGS:
            self._mode = "ABSTRACT"
        elif name in REFERENCE_HEADINGS:
            self._mode = "REFERENCE"
        elif level == 1 or self._mode != "REFERENCE":
            self._mode = "BODY"

    def _close_section(self) -> None:
        if self._abstract:
            text = " ".join(b.text for b in self._abstract)
            self._emit("ABSTRACT", text[:MAX_CHARS], self._abstract[0].page, self._abstract[-1].page)
            self._abstract = []
        self._flush_body(final=True)

    # ---- body text --------------------------------------------------------------------------------------------

    def _body(self, b: Block) -> None:
        sents = sentences(b.text)
        for i, s in enumerate(sents):
            pieces = [s] if tokens(s) <= TARGET_MAX else _hard_split(s, TARGET_MIN)
            for j, p in enumerate(pieces):
                last = i == len(sents) - 1 and j == len(pieces) - 1
                self._add(_Unit(p, b.page, tokens(p), last))

    def _add(self, u: _Unit) -> None:
        total = sum(x.tokens for x in self._units)
        if self._units and total + u.tokens > TARGET_MAX:
            self._flush_body()
        self._units.append(u)
        total = sum(x.tokens for x in self._units)
        if u.paragraph_end and total >= TARGET_MIN:
            self._flush_body()

    def _flush_body(self, final: bool = False) -> None:
        units = self._units
        if not units or all(x.overlap for x in units):
            self._units = []
            return
        text, prev_end = "", False
        for x in units:
            sep = "" if not text else ("\n\n" if prev_end else " ")
            text += sep + x.text
            prev_end = x.paragraph_end
        self._emit("TEXT", text, min(x.page for x in units), max(x.page for x in units))
        if final:
            self._units = []
            return
        tail, n = [], 0
        for x in reversed(units):   # overlap: whole sentences, at most 60 tokens, same section
            if n + x.tokens > OVERLAP:
                break
            tail.insert(0, x)
            n += x.tokens
        self._units = [_Unit(x.text, x.page, x.tokens, x.paragraph_end, overlap=True) for x in tail]

    # ---- tables and references --------------------------------------------------------------------------------

    def _table(self, b: Block) -> None:
        caption = (b.caption or "").strip()
        rows = [r for r in b.text.split("\n") if r.strip()]
        header = rows[:2] if len(rows) >= 2 and set(rows[1].replace("|", "").strip()) <= set("-: ") else rows[:1]
        body = rows[len(header):]
        prefix = (caption + "\n\n" if caption else "") + "\n".join(header)
        piece: list[str] = []
        for r in body:
            if piece and tokens(prefix) + tokens("\n".join(piece + [r])) > TARGET_MAX:
                self._emit("TABLE", prefix + "\n" + "\n".join(piece), b.page, b.page, {"tablePart": True})
                piece = []
            piece.append(r)
        if piece or not body:
            self._emit("TABLE", (prefix + "\n" + "\n".join(piece)).strip(), b.page, b.page)

    def _reference(self, b: Block) -> None:
        for piece in _hard_split(b.text, TARGET_MAX) if tokens(b.text) > TARGET_MAX else [b.text]:
            self._emit("REFERENCE", piece, b.page, b.page)

    # ---- output -----------------------------------------------------------------------------------------------

    def _emit(self, kind: str, text: str, first: int, last: int, extra: dict | None = None) -> None:
        text = text.strip()
        if not text:
            return
        text = text[:MAX_CHARS]
        locator = {"pages": list(range(first, last + 1)), "parser": self.parser}
        if extra:
            locator.update(extra)
        self.chunks.append(Chunk(len(self.chunks), kind, self.section, first, last, text, tokens(text), locator))


def chunk(blocks: list[Block], parser: str = "") -> list[Chunk]:
    return Chunker(parser).run(blocks)


def embedding_text(title: str | None, c: Chunk) -> str:
    """Ch.22.3: the embedded text is prefixed with title and section path; the stored content stays the passage."""
    head = "\n".join(x for x in (title, c.section_path) if x)
    return f"{head}\n\n{c.content}" if head else c.content
