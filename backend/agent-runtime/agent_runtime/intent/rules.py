"""Keyword and phrase rules from ``contracts/intent-rules.yaml`` (blueprint Ch.8.1 fallback).

Mirror of the Core's ``IntentRules`` (same file, same matching), used by the fake LLM provider so that
``LLM_PROVIDER=fake`` gives sensible intents. A pattern matches as a whole word or phrase; a trailing ``*`` matches
any word that starts with it. The rule matched earliest gives the primary intent (ties: file order).
"""
import re
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

import yaml

RULES_FILE = Path(__file__).resolve().parents[4] / "contracts" / "intent-rules.yaml"
PRIMARY_WEIGHT, SECONDARY_WEIGHT = 1.0, 0.5


@dataclass(frozen=True)
class Rule:
    task_type: str
    capabilities: tuple[str, ...]
    patterns: tuple[re.Pattern, ...]


@dataclass(frozen=True)
class RulesIntent:
    primary: str | None
    secondary: list[str]
    capabilities: dict[str, float]     # capability -> weight

    @property
    def matched(self) -> bool:
        return self.primary is not None


def compile_pattern(pattern: str) -> re.Pattern:
    p = pattern.strip().lower()
    prefix = p.endswith("*")
    body = r"\s+".join(re.escape(w) for w in p.rstrip("*").split())
    return re.compile(r"(?<![a-z0-9])" + body + (r"[a-z0-9-]*" if prefix else r"(?![a-z0-9])"))


@lru_cache
def load_rules(path: Path = RULES_FILE) -> tuple[Rule, ...]:
    raw = yaml.safe_load(path.read_text())
    return tuple(Rule(r["task_type"], tuple(r["capabilities"]), tuple(compile_pattern(p) for p in r["patterns"]))
                 for r in raw["rules"])


def analyse(text: str, rules: tuple[Rule, ...] | None = None) -> RulesIntent:
    rules = rules if rules is not None else load_rules()
    lowered = text.lower()
    hits: list[tuple[int, int, Rule]] = []
    for index, rule in enumerate(rules):
        positions = [m.start() for p in rule.patterns if (m := p.search(lowered))]
        if positions:
            hits.append((min(positions), index, rule))
    hits.sort(key=lambda h: (h[0], h[1]))
    task_types: list[str] = []
    weights: dict[str, float] = {}
    for rank, (_, _, rule) in enumerate(hits):
        if rule.task_type not in task_types:
            task_types.append(rule.task_type)
        weight = PRIMARY_WEIGHT if rank == 0 else SECONDARY_WEIGHT
        for capability in rule.capabilities:
            weights[capability] = max(weights.get(capability, 0.0), weight)
    return RulesIntent(task_types[0] if task_types else None, task_types[1:], weights)
