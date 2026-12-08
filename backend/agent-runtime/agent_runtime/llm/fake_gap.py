"""Fake-provider behaviour for the Research Gap Agent (U14), so ``LLM_PROVIDER=fake`` runs it end to end.

One EVIDENCE_BACKED gap quotes the first passage that states a limitation (the word "limit"), or none when no passage
does; one SPECULATIVE gap has no quote; one handoff asks for ``paper.search`` with an extra field the target's schema
does not accept, so the Core's field filter is exercised (Workflow E).
"""
import re

from agent_runtime.llm.fake import ENRICHERS, FAKE_NOTICE, quote_of

_FOCUS = re.compile(r"Focus question: (.+)")


def _focus(messages: list[dict]) -> str:
    for m in messages:
        if m.get("role") == "user" and isinstance(m.get("content"), str) and (f := _FOCUS.search(m["content"])):
            return f.group(1).strip()
    return "the focus question"


def gaps(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    focus = _focus(messages)
    hit = next((p for p in passages if "limit" in p["text"].casefold()), None)
    quote = quote_of(hit["text"]) if hit else None
    found = []
    if quote:
        found.append({"title": "Limited evaluation in field conditions", "gap_type": "EVALUATION",
                      "label": "EVIDENCE_BACKED",
                      "description": "A source states a limitation of its own evaluation.",
                      "supporting": [{"chunk_id": hit["chunk_id"], "quote": quote}], "counter_evidence": [],
                      "coverage": "Not found among the passages provided.",
                      "suggested_direction": "Evaluate the method on independent field data."})
    found.append({"title": "Long-term robustness across seasons", "gap_type": "CONTEXTUAL", "label": "SPECULATIVE",
                  "description": "No passage reports results across several growing seasons.",
                  "supporting": [], "counter_evidence": [], "coverage": "Not found among the passages provided.",
                  "suggested_direction": "Collect data over several seasons."})
    out["gaps"] = found
    out["sources_examined"] = len({p["document_id"] for p in passages})
    out["external_search_run"] = False
    out["summary"] = f"Fake gap analysis of {len(passages)} passage(s): {len(found)} gap(s). {FAKE_NOTICE}"
    out["handoffs"] = [{"needed_capability": "paper.search",
                        "reason": "Recent field studies could confirm or close the evaluation gap.",
                        "proposed_input": {"query": focus[:200] if len(focus) >= 3 else "field evaluation",
                                           "from_year": 2021, "not_a_discovery_field": True}}]
    return out


ENRICHERS["ResearchGapOutput"] = gaps
