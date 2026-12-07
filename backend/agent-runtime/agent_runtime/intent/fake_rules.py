"""What the fake LLM provider answers to the Intent Analyzer (``LLM_PROVIDER=fake``).

Deterministic and keyless: the shared keyword rules (``contracts/intent-rules.yaml``) give the intent, and each
agent is rated by how much of it the agent's card covers. A request no rule matches is treated as out of scope.
"""
import json
import re

from agent_runtime.intent.rules import analyse
from agent_runtime.llm.fake import ENRICHERS

_DATA = re.compile(r"<untrusted_data>(.*?)</untrusted_data>", re.S)


def request_of(messages: list[dict]) -> dict:
    for m in messages:
        if m.get("role") == "user" and isinstance(m.get("content"), str):
            found = _DATA.search(m["content"])
            if found:
                try:
                    data = json.loads(found.group(1))
                except json.JSONDecodeError:
                    return {}
                return data if isinstance(data, dict) else {}
    return {}


def fake_intent(_out: dict, _passages: list[dict], messages: list[dict]) -> dict:
    req = request_of(messages)
    text = str(req.get("requestText", ""))
    rules = analyse(text)
    context = req.get("projectContext") or {}
    intent = {
        "domain": context.get("domain") or context.get("researchTopic"),
        "userIntent": rules.primary,
        "secondaryIntents": rules.secondary,
        "tasks": [t.lower().replace("_", " ") for t in filter(None, [rules.primary, *rules.secondary])],
        "requiredCapabilities": [{"capability": c, "weight": w} for c, w in rules.capabilities.items()],
        "projectContextUsed": [k for k in ("researchTopic", "readyDocuments") if k in context],
        "requiredDocuments": None,
        "dependencies": ([{"before": "gap.identify", "needs": "literature.compare"}]
                         if {"gap.identify", "literature.compare"} <= rules.capabilities.keys() else []),
        "expectedOutput": "fake analysis (LLM_PROVIDER=fake)",
        "ambiguities": [],
        "inScope": rules.matched,
        "outOfScopeReason": None if rules.matched else "The request does not ask for research work.",
    }
    ratings = []
    for card in req.get("agents") or []:
        caps = set(card.get("capabilities") or [])
        types = set(card.get("taskTypes") or [])
        covered = [c for c in rules.capabilities if c in caps]
        if not rules.matched or not (covered or types & {rules.primary, *rules.secondary}):
            relevance = 0
        elif rules.primary in types or any(rules.capabilities[c] == 1.0 for c in covered):
            relevance = 3
        else:
            relevance = 2
        rationale = (f"Covers {', '.join(covered)} from the request." if covered and relevance else "")
        ratings.append({"agentId": card.get("agentId", ""), "relevance": relevance, "rationale": rationale})
    return {"intent": intent, "ratings": ratings}


ENRICHERS["IntentAnalysis"] = fake_intent
