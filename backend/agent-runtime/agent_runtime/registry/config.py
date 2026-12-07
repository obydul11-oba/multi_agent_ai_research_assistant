"""Agent configuration model (blueprint Ch.11.4, tested in Appendix C) plus catalog metadata.

``AgentConfig`` is exactly the blueprint's model: its canonical JSON is what ``manifest_sha256`` covers, and the
worker refuses a version whose deployed hash differs from the published one (Ch.9.4 "Load").

``taskTypes`` and ``prerequisites`` are catalog metadata read by Java (Ch.9.3); they live in the same YAML file but
outside ``AgentConfig``, so editing them does not change the execution identity of an agent version.
"""
import hashlib
import json
from enum import StrEnum

from pydantic import Field, model_validator

from agent_runtime.schemas.common import Strict


class ModelConfig(Strict):
    model_alias: str  # resolved by deployment config
    temperature: float = Field(ge=0, le=1)
    max_output_tokens: int = Field(gt=0)


class ExecutionConfig(Strict):
    timeout_s: int = Field(gt=0, le=3600)
    max_attempts: int = Field(ge=1, le=5)
    max_tool_rounds: int = Field(ge=0, le=20)
    max_repairs: int = Field(ge=0, le=2)
    token_budget: int = Field(gt=0)


class AgentConfig(Strict):
    id: str = Field(pattern=r"^[a-z][a-z0-9-]{2,63}$")
    version: str
    name: str
    description: str
    role: str
    instructions: str
    capabilities: list[str] = Field(min_length=1)
    tools: dict[str, int]  # tool_id -> max calls per execution
    model: ModelConfig
    execution: ExecutionConfig

    def sha256(self) -> str:
        canonical = json.dumps(self.model_dump(mode="json"), sort_keys=True)
        return hashlib.sha256(canonical.encode()).hexdigest()


class Severity(StrEnum):
    REQUIRED = "REQUIRED"
    RECOMMENDED = "RECOMMENDED"


class PrerequisiteAlternative(Strict):
    type: str
    minimum: int = Field(default=1, ge=1)


class Prerequisite(Strict):
    """A project condition checked by Java before recommending or starting an agent (Ch.10.4).

    ``capability``: applies only when this capability is required (e.g. DATA_FILE only for ``stats.compute``).
    ``any_of``: the prerequisite is also met if any alternative is met (e.g. 5 findings OR 5 documents).
    """
    type: str
    minimum: int = Field(default=1, ge=1)
    severity: Severity
    capability: str | None = None
    any_of: list[PrerequisiteAlternative] = Field(default_factory=list, alias="anyOf")
    note: str | None = None

    model_config = {"extra": "forbid", "populate_by_name": True}


class AgentManifest(Strict):
    """One file under ``manifests/``: the agent's configuration plus catalog metadata."""
    config: AgentConfig
    task_types: list[str] = Field(min_length=1)
    prerequisites: list[Prerequisite] = Field(default_factory=list)

    @model_validator(mode="before")
    @classmethod
    def _split(cls, raw: dict) -> dict:
        if "config" in raw:
            return raw
        data = dict(raw)
        task_types = data.pop("taskTypes", None)
        prerequisites = data.pop("prerequisites", [])
        return {"config": data, "task_types": task_types, "prerequisites": prerequisites}
