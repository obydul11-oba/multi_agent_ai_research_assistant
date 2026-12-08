"""Fake-provider behaviour for the Literature Review Agent (U13), so ``LLM_PROVIDER=fake`` runs it end to end.

Per document (``PaperRecord``): for each requested dimension, the first passage that mentions the dimension's word
gives the value (a verbatim prefix, so the numeric check passes) and its chunk id; otherwise "not reported". The
summary and two findings quote the first passages. Synthesis (``LiteratureReviewOutput``): a common finding for every
dimension that two or more records report; the matrix is left to the platform.
"""
import json
import re

from agent_runtime.llm.fake import ENRICHERS, FAKE_NOTICE, quote_of

_ORDER = re.compile(r"in this order: (\[.*?\])")
_DOC = re.compile(r"Read only document (\S+) ")
_BLOCKS = re.compile(r"<untrusted_data>(.*?)</untrusted_data>", re.S)


def _user(messages: list[dict]) -> str:
    return next((m["content"] for m in messages if m.get("role") == "user" and isinstance(m.get("content"), str)), "")


def record(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    text = _user(messages)
    dims = json.loads(m.group(1)) if (m := _ORDER.search(text)) else []
    doc = (m.group(1) if (m := _DOC.search(text)) else None) or (passages[0]["document_id"] if passages else "")
    cells = []
    for dim in dims:
        word = dim.casefold().split()[0] if dim.split() else dim.casefold()
        hit = next((p for p in passages if word and word in p["text"].casefold()), None)
        quote = quote_of(hit["text"], 120) if hit else None
        cells.append({"dimension": dim, "value": quote, "chunk_ids": [hit["chunk_id"]]} if quote
                     else {"dimension": dim, "value": "not reported", "chunk_ids": []})
    first = passages[0] if passages else None
    findings = []
    for p in passages[:2]:
        quote = quote_of(p["text"])
        if quote:
            findings.append({"statement": f"The source reports: {quote_of(quote, 80)}", "finding_type": "SUPPORTED",
                             "evidence": [{"chunk_id": p["chunk_id"], "quote": quote}]})
    return {"document_id": doc,
            "summary": (f"Fake summary: {quote_of(first['text'], 200)}" if first else "No passages.") + f" {FAKE_NOTICE}",
            "summary_chunk_ids": [first["chunk_id"]] if first else [], "cells": cells, "findings": findings}


def synthesis(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    blocks = _BLOCKS.findall(_user(messages))
    try:
        records = json.loads(blocks[1]) if len(blocks) > 1 else []
    except json.JSONDecodeError:
        records = []
    reported: dict[str, list[str]] = {}
    for r in records:
        for c in r.get("cells", []):
            if c.get("value") != "not reported":
                reported.setdefault(c["dimension"], []).append(r["document_id"])
    out["common_findings"] = [f"{len(docs)} documents report their {dim}." for dim, docs in reported.items()
                              if len(docs) >= 2]
    out["summary"] = f"Fake review of {len(records)} document(s). {FAKE_NOTICE}"
    out["matrix"], out["paper_summaries"], out["disagreements"] = [], [], []
    return out


ENRICHERS["PaperRecord"] = record
ENRICHERS["LiteratureReviewOutput"] = synthesis
