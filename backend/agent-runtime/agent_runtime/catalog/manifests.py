"""Loads and validates agent manifests against the closed vocabulary and the tool catalog (blueprint Ch.9.2-9.6).

Everything here is deterministic and offline, so CI can run it before publishing (Ch.9.4 "CI: schema checks").
"""
from dataclasses import dataclass
from pathlib import Path

import yaml
from pydantic import BaseModel

from agent_runtime.agents import (academic_writing, critical_reviewer, dataset_discovery, literature_review,
                                  methodology, question_hypothesis, research_discovery, research_gap,
                                  statistical_analysis)
from agent_runtime.registry.config import AgentManifest
from agent_runtime.tools.catalog import TOOLS_BY_ID

RUNTIME_ROOT = Path(__file__).resolve().parents[2]
REPO_ROOT = RUNTIME_ROOT.parents[1]
MANIFEST_DIR = RUNTIME_ROOT / "manifests"
VOCABULARY_FILE = REPO_ROOT / "contracts" / "capabilities.yaml"

#: agent id -> (input model, output model). The schema of record for each agent (Ch.9.2 "generated from Pydantic").
AGENT_SCHEMAS: dict[str, tuple[type[BaseModel], type[BaseModel]]] = {
    "research-discovery": (research_discovery.ResearchDiscoveryInput, research_discovery.ResearchDiscoveryOutput),
    "literature-review": (literature_review.LiteratureReviewInput, literature_review.LiteratureReviewOutput),
    "research-gap": (research_gap.ResearchGapInput, research_gap.ResearchGapOutput),
    "question-hypothesis": (question_hypothesis.QuestionHypothesisInput,
                            question_hypothesis.QuestionHypothesisOutput),
    "methodology": (methodology.MethodologyInput, methodology.MethodologyOutput),
    "dataset-discovery": (dataset_discovery.DatasetDiscoveryInput, dataset_discovery.DatasetDiscoveryOutput),
    "statistical-analysis": (statistical_analysis.StatisticalAnalysisInput,
                             statistical_analysis.StatisticalAnalysisOutput),
    "academic-writing": (academic_writing.AcademicWritingInput, academic_writing.AcademicWritingOutput),
    "critical-reviewer": (critical_reviewer.CriticalReviewerInput, critical_reviewer.CriticalReviewerOutput),
}


@dataclass(frozen=True)
class Vocabulary:
    capabilities: dict[str, str]
    task_types: dict[str, str]
    prerequisite_types: dict[str, str]


def load_vocabulary(path: Path = VOCABULARY_FILE) -> Vocabulary:
    raw = yaml.safe_load(path.read_text())
    return Vocabulary(raw["capabilities"], raw["task_types"], raw["prerequisite_types"])


def load_manifests(directory: Path = MANIFEST_DIR) -> list[AgentManifest]:
    manifests = [AgentManifest.model_validate(yaml.safe_load(p.read_text()))
                 for p in sorted(directory.glob("*.yaml"))]
    ids = [m.config.id for m in manifests]
    if len(ids) != len(set(ids)):
        raise ValueError(f"duplicate agent ids in {directory}")
    return manifests


def problems(manifest: AgentManifest, vocab: Vocabulary) -> list[str]:
    """Everything that would make the Core reject this manifest, as readable messages."""
    c = manifest.config
    found = []
    found += [f"{c.id}: unknown capability {x}" for x in c.capabilities if x not in vocab.capabilities]
    found += [f"{c.id}: unknown task type {x}" for x in manifest.task_types if x not in vocab.task_types]
    found += [f"{c.id}: unknown tool {t}" for t in c.tools if t not in TOOLS_BY_ID]
    found += [f"{c.id}: tool {t} budget must be positive" for t, n in c.tools.items() if n <= 0]
    for p in manifest.prerequisites:
        if p.type not in vocab.prerequisite_types:
            found.append(f"{c.id}: unknown prerequisite type {p.type}")
        if p.capability and p.capability not in c.capabilities:
            found.append(f"{c.id}: prerequisite scoped to capability {p.capability} that the agent lacks")
        found += [f"{c.id}: unknown prerequisite type {a.type}" for a in p.any_of
                  if a.type not in vocab.prerequisite_types]
    if c.id not in AGENT_SCHEMAS:
        found.append(f"{c.id}: no input/output schema registered in AGENT_SCHEMAS")
    return found


def schema_major(version: str) -> str:
    return version.split(".", 1)[0]


def agent_payload(manifest: AgentManifest) -> dict:
    """Body item for POST /internal/v1/admin/agent-manifests."""
    c = manifest.config
    input_model, output_model = AGENT_SCHEMAS[c.id]
    return {
        "id": c.id,
        "version": c.version,
        "name": c.name,
        "description": c.description,
        "role": c.role,
        "instructions": c.instructions,
        "capabilities": c.capabilities,
        "taskTypes": manifest.task_types,
        "tools": c.tools,
        "model": c.model.model_dump(mode="json"),
        "execution": c.execution.model_dump(mode="json"),
        "prerequisites": [_prerequisite(p) for p in manifest.prerequisites],
        "inputSchema": input_model.model_json_schema(),
        "outputSchema": output_model.model_json_schema(),
        "manifestSha256": c.sha256(),
    }


def _prerequisite(p) -> dict:
    """camelCase keys (``anyOf``) as Java reads them; optional fields omitted when empty."""
    d = p.model_dump(mode="json", by_alias=True, exclude_none=True)
    if not d.get("anyOf"):
        d.pop("anyOf", None)
    return d


def tool_payloads() -> list[dict]:
    """Body items for POST /internal/v1/admin/tool-manifests."""
    return [{
        "id": t.id,
        "name": t.name,
        "description": t.description,
        "version": t.version,
        "sideEffect": t.side_effect.value,
        "inputSchema": t.input_model.model_json_schema(),
        "outputSchema": t.output_model.model_json_schema(),
        "timeoutMs": t.timeout_ms,
        "rateLimitPerMin": t.rate_limit_per_min,
        "enabled": t.enabled,
    } for t in TOOLS_BY_ID.values()]
