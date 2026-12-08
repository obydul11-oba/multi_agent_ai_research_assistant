"""Context assembly (blueprint Ch.8.2, Ch.15.2).

Fits what the Core offers for one execution into the per-section token budgets, removes duplicates, keeps any one
document from crowding out the rest, and records what went in and what was left out (the context manifest):

=====================  ===========================================================================
Section                Budget (tokens)
=====================  ===========================================================================
header + notes          2,000
findings + outputs      8,000  (APPROVED only; SUPPORTED first, as the Core orders them)
conversation            4,000  (the last 6 messages verbatim, older ones as the rolling summary)
passages               30,000  (retrieved chunks, deduplicated, at most 6 per document)
tool results           10,000  (enforced by the tool gateway)
=====================  ===========================================================================

Token counts are estimated as characters / 4 (no tokenizer dependency; Deviation D41).
"""
import json
from dataclasses import dataclass, field
from typing import Any

from agent_runtime.schemas.common import Passage

BUDGETS = {"header_notes": 2_000, "findings_outputs": 8_000, "conversation": 4_000, "passages": 30_000,
           "tool_results": 10_000}
PER_DOCUMENT_PASSAGES = 6
SUMMARY_MAX_CHARS = 8_000


def tokens(text: str) -> int:
    return len(text) // 4 + 1


def _norm(text: str) -> str:
    return " ".join(text.split()).casefold()


@dataclass
class Assembled:
    passages: list[Passage]
    knowledge: dict[str, Any]          # rendered into the <project_knowledge> block
    manifest: dict[str, Any]
    limitations: list[str] = field(default_factory=list)

    def block(self) -> str:
        """The <project_knowledge> block; "<" is escaped so stored text cannot close the delimiter."""
        if not any(self.knowledge.values()):
            return ""
        return "<project_knowledge>" + json.dumps(self.knowledge).replace("<", "\\u003c") + "</project_knowledge>"


def select_passages(passages: list[Passage], budget: int = BUDGETS["passages"],
                    per_document: int = PER_DOCUMENT_PASSAGES) -> tuple[list[Passage], int]:
    """Best first (the Core's fused order): drop repeats of a chunk or of identical text, cap each document, stop at
    the budget. Returns the kept passages and how many were dropped."""
    kept, seen_ids, seen_text, per_doc, used = [], set(), set(), {}, 0
    for p in passages:
        key = _norm(p.text)
        if p.chunk_id in seen_ids or key in seen_text or per_doc.get(p.document_id, 0) >= per_document:
            continue
        cost = tokens(p.text)
        if used + cost > budget:
            continue
        kept.append(p)
        seen_ids.add(p.chunk_id)
        seen_text.add(key)
        per_doc[p.document_id] = per_doc.get(p.document_id, 0) + 1
        used += cost
    return kept, len(passages) - len(kept)


def fit_in_order(passages: list[Passage], budget: int) -> tuple[list[Passage], int]:
    """Keeps passages in the order given (reading order) until the budget is spent; returns them and how many were
    left out. Used for a document read whole, where no document cap applies."""
    kept, used = [], 0
    for p in passages:
        cost = tokens(p.text)
        if used + cost > budget:
            break
        kept.append(p)
        used += cost
    return kept, len(passages) - len(kept)


def _fit(items: list[dict], budget: int) -> tuple[list[dict], int]:
    """Keeps items in order while they fit."""
    out, used = [], 0
    for item in items:
        cost = tokens(json.dumps(item))
        if used + cost > budget:
            break
        out.append(item)
        used += cost
    return out, len(items) - len(out)


def assemble(context: dict[str, Any] | None, passages: list[Passage], summary: str | None = None,
             summary_through_seq: int | None = None, lexical_only: bool = False) -> Assembled:
    """Builds the prompt context from the Core's ``/context`` answer and the retrieved passages.

    ``summary`` / ``summary_through_seq`` override the stored conversation summary when the runtime has just
    extended it.
    """
    ctx = context or {}
    kept, dropped_passages = select_passages(passages)
    knowledge: dict[str, Any] = {}
    omitted: dict[str, int] = {}

    # Header and notes share one budget; the header always goes in.
    header = ctx.get("project") or {}
    if header:
        knowledge["project"] = {k: v for k, v in header.items() if v}
    notes = [{"title": n.get("title"), "body": n.get("body")} for n in ctx.get("notes", [])]
    note_ids = [n.get("noteId") for n in ctx.get("notes", [])]
    notes_kept, omitted["notes"] = _fit(notes, BUDGETS["header_notes"] - tokens(json.dumps(header)))
    if notes_kept:
        knowledge["notes"] = notes_kept

    # Approved findings first, then approved outputs, in one budget.
    findings = [{k: f.get(k) for k in ("findingType", "category", "statement", "stale", "quotes")}
                for f in ctx.get("findings", [])]
    findings_kept, omitted["findings"] = _fit(findings, BUDGETS["findings_outputs"])
    used = sum(tokens(json.dumps(f)) for f in findings_kept)
    outputs = [{"agentId": o.get("agentId"), "summary": o.get("summary")} for o in ctx.get("outputs", [])]
    outputs_kept, omitted["outputs"] = _fit(outputs, max(0, BUDGETS["findings_outputs"] - used))
    if findings_kept:
        knowledge["approvedFindings"] = findings_kept
    if outputs_kept:
        knowledge["approvedOutputs"] = outputs_kept

    # Conversation: the rolling summary plus the most recent messages, newest kept first when trimming.
    conv = ctx.get("conversation") or {}
    text = summary if summary is not None else conv.get("summary") or ""
    through = summary_through_seq if summary_through_seq is not None else conv.get("summaryThroughSeq", 0)
    recent = [{"author": m.get("author"), "content": m.get("content")} for m in conv.get("recent", [])]
    budget = BUDGETS["conversation"] - (tokens(text) if text else 0)
    recent_kept, omitted["messages"] = _fit(list(reversed(recent)), max(0, budget))
    recent_kept.reverse()
    if text or recent_kept:
        knowledge["conversation"] = {"summary": text, "recentMessages": recent_kept}

    unreadable = ctx.get("omittedDocuments", [])
    limitations = []
    if unreadable:
        names = ", ".join(sorted(d.get("filename") or d.get("documentId", "?") for d in unreadable))
        limitations.append(f"{len(unreadable)} selected document(s) could not be read and were left out: {names}.")
    if lexical_only:
        limitations.append("Semantic search was unavailable; passages were found by full-text search only.")
    omitted["passages"] = dropped_passages
    manifest = {
        "chunkIds": [p.chunk_id for p in kept],
        "findingIds": [f.get("findingId") for f in ctx.get("findings", [])][:len(findings_kept)],
        "noteIds": note_ids[:len(notes_kept)],
        "outputIds": [o.get("outputId") for o in ctx.get("outputs", [])][:len(outputs_kept)],
        "conversationThroughSeq": through,
        "omittedDocuments": [d.get("documentId") for d in unreadable],
        "omitted": {k: v for k, v in omitted.items() if v},
        "retrieval": "LEXICAL" if lexical_only else "HYBRID",
        "budgets": BUDGETS,
    }
    return Assembled(kept, knowledge, manifest, limitations)
