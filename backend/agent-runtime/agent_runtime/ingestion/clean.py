"""Cleaning (Ch.22.1 "Cleaning"): remove running headers and footers, fix hyphenation, normalise Unicode. Numbers
are never altered: only NFC composition, ligatures and invisible characters change, and line-break hyphens are
removed only between lower-case letters. The raw extraction is kept in object storage, untouched.
"""
import re
import unicodedata
from dataclasses import dataclass, field

from agent_runtime.schemas.ingestion import Block, BlockKind, ParsedDocument

LIGATURES = {"ﬀ": "ff", "ﬁ": "fi", "ﬂ": "fl", "ﬃ": "ffi", "ﬄ": "ffl", "ﬅ": "st",
             "ﬆ": "st"}
INVISIBLE = re.compile("[­​‌‍⁠﻿]")
HYPHEN_BREAK = re.compile(r"(?<=[a-z])-\n(?=[a-z])")
SPACES = re.compile(r"[ \t ]+")


@dataclass
class CleanReport:
    header_footer_removed: int = 0
    hyphenation_fixed: int = 0
    empty_dropped: int = 0
    notes: list[str] = field(default_factory=list)

    def as_dict(self) -> dict:
        return {"headerFooterRemoved": self.header_footer_removed, "hyphenationFixed": self.hyphenation_fixed,
                "emptyDropped": self.empty_dropped}


def normalise(text: str) -> str:
    text = unicodedata.normalize("NFC", text)
    for lig, plain in LIGATURES.items():
        text = text.replace(lig, plain)
    return INVISIBLE.sub("", text)


def clean_text(text: str, report: CleanReport | None = None) -> str:
    text = normalise(text)
    fixed, n = HYPHEN_BREAK.subn("", text)
    if report:
        report.hyphenation_fixed += n
    lines = [SPACES.sub(" ", ln).strip() for ln in fixed.split("\n")]
    return " ".join(ln for ln in lines if ln)


def clean(doc: ParsedDocument) -> tuple[list[Block], CleanReport]:
    report = CleanReport()
    out: list[Block] = []
    for b in doc.blocks:
        if b.kind is BlockKind.HEADER_FOOTER:
            report.header_footer_removed += 1
            continue
        if b.kind is BlockKind.TABLE:   # keep the Markdown rows; only normalise characters
            text = "\n".join(SPACES.sub(" ", ln).rstrip() for ln in normalise(b.text).split("\n")).strip()
        else:
            text = clean_text(b.text, report)
        if not text:
            report.empty_dropped += 1
            continue
        caption = clean_text(b.caption) if b.caption else None
        out.append(b.model_copy(update={"text": text, "caption": caption}))
    return out, report
