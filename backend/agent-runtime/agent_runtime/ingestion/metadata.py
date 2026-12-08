"""Bibliographic metadata from the document itself (Ch.22.1 "Metadata"): title, authors, year, DOI and abstract.
Everything found here stays UNVERIFIED until it is confirmed against Crossref or OpenAlex (U11/U12)."""
import datetime as dt
import re
from collections import Counter

from agent_runtime.schemas.ingestion import Block, BlockKind, ParsedDocument

DOI = re.compile(r"\b(10\.\d{4,9}/[^\s\"<>]+)", re.IGNORECASE)
YEAR = re.compile(r"\b(19[5-9]\d|20\d\d)\b")
_INLINE_ABSTRACT = re.compile(r"(?:^|(?<=\s))abstract\b[\s.:—–-]*", re.IGNORECASE)
_BAD_INFO_TITLE = re.compile(r"^(untitled|microsoft word|document\d*|.*\.(docx?|pdf|tex))", re.IGNORECASE)


def extract(doc: ParsedDocument, blocks: list[Block]) -> dict:
    first = [b for b in blocks if b.page == 1]
    first_two = " ".join(b.text for b in blocks if b.page <= 2)
    meta: dict = {}
    title = _title(doc, first)
    if title:
        meta["title"] = title
    authors = _authors(doc)
    if authors:
        meta["authors"] = authors
    m = DOI.search(first_two)
    if m:
        meta["doi"] = m.group(1).rstrip(".,;)]}")
    year = _year(" ".join(b.text for b in first))
    if year:
        meta["year"] = year
    abstract = _abstract(blocks)
    if abstract:
        meta["abstract"] = abstract
    return meta


def _title(doc: ParsedDocument, first: list[Block]) -> str | None:
    for b in first:
        if b.kind is BlockKind.TITLE and 5 <= len(b.text) <= 300:
            return b.text
    info = doc.info.get("Title", "").strip()
    if 10 <= len(info) <= 300 and not _BAD_INFO_TITLE.match(info):
        return info
    for b in first[:6]:
        if b.kind in (BlockKind.HEADING, BlockKind.TEXT) and 10 <= len(b.text) <= 200 \
                and not b.text.lower().startswith(("abstract", "arxiv", "doi", "http")) and not b.text.endswith("."):
            return b.text
    return None


def _authors(doc: ParsedDocument) -> list[str]:
    raw = doc.info.get("Author", "")
    parts = re.split(r";|,| and ", raw)
    return [p.strip() for p in parts if 2 <= len(p.strip()) <= 100][:50]


def _year(text: str) -> int | None:
    now = dt.date.today().year
    years = [int(y) for y in YEAR.findall(text) if int(y) <= now]
    if not years:
        return None
    counts = Counter(years)
    return max(counts, key=lambda y: (counts[y], y))


def _abstract(blocks: list[Block]) -> str | None:
    for i, b in enumerate(blocks):
        if b.kind is BlockKind.HEADING and b.text.strip().rstrip(".:").lower() == "abstract":
            parts = []
            for nxt in blocks[i + 1:]:
                if nxt.kind is BlockKind.HEADING:
                    break
                if nxt.kind is BlockKind.TEXT:
                    parts.append(nxt.text)
            return " ".join(parts)[:5000] or None
        if b.kind is BlockKind.TEXT and b.page <= 2:   # "Abstract— ..." run into a paragraph
            m = _INLINE_ABSTRACT.search(b.text)
            if m and len(b.text) - m.end() >= 100:
                return b.text[m.end():].strip()[:5000]
    return None
