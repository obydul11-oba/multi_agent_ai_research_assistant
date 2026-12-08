"""Fake-provider behaviour for the Research Discovery Agent (``LLM_PROVIDER=fake``).

First call: asks for one academic_search built from the "Search request" line of the task prompt. Second call: lists
every returned record as a candidate, with the provider ids copied exactly, as the governing rule requires.
"""
import json
import re
from typing import Any

from agent_runtime.llm.fake import ENRICHERS, TOOL_PLANS

TITLE = "ResearchDiscoveryOutput"
_REQUEST = re.compile(r"Search request: (\{.*\})")
_UNTRUSTED = re.compile(r"<untrusted_data>(.*?)</untrusted_data>", re.S)


def _request(messages: list[dict[str, Any]]) -> dict:
    for m in messages:
        if m.get("role") == "user" and isinstance(m.get("content"), str):
            found = _REQUEST.search(m["content"])
            if found:
                return json.loads(found.group(1))
    return {}


def plan(messages: list[dict], tools: list[dict]) -> list[dict] | None:
    if any(m.get("role") == "tool" for m in messages) or "academic_search" not in {t["name"] for t in tools}:
        return None
    req = _request(messages)
    args = {"query": (req.get("query") or req.get("topic") or "research")[:300],
            "limit": min(max(2 * int(req.get("max_results", 25)), 10), 50)}   # over-fetch: filters drop some
    for key in ("from_year", "to_year", "open_access_only"):
        if req.get(key) is not None:
            args[key] = req[key]
    return [{"call_id": "fake-search-1", "name": "academic_search", "arguments": args}]


def enrich(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    req = _request(messages)
    terms = (req.get("query") or req.get("topic") or "")[:80]
    records = []
    for m in messages:
        if m.get("role") == "tool":
            found = _UNTRUSTED.search(str(m.get("content", "")))
            envelope = json.loads(found.group(1)) if found else {}
            if envelope.get("outcome") == "OK":
                records += (envelope.get("data") or {}).get("records", [])
    out["candidates"] = [{
        "provider": r["provider"], "provider_record_id": r["provider_record_id"], "title": r["title"],
        "authors": r.get("authors", []), "year": r.get("year"), "venue": r.get("venue"), "doi": r.get("doi"),
        "url": r.get("url"), "abstract": r.get("abstract"), "external_ids": r.get("external_ids", {}),
        "relevance_reason": f"Title and abstract match the request terms: {terms}",
        "access_status": "UNKNOWN" if r.get("open_access") is None else "OPEN" if r["open_access"] else "CLOSED",
    } for r in records]
    out["search_log"] = [{"provider": "fake", "query": terms or "research", "filters": {},
                          "searched_at": "2026-01-01T00:00:00+00:00", "result_count": len(records)}]
    out["excluded_count"], out["exclusion_reasons"] = 0, []
    out["claims"] = [c for c in out.get("claims", []) if c.get("evidence")] + [{
        "statement": f"The search returned {len(records)} candidate works for the request; relevance is judged "
                     "from titles and abstracts only.", "finding_type": "INTERPRETATION", "evidence": []}]
    return out


TOOL_PLANS[TITLE] = plan
ENRICHERS[TITLE] = enrich
