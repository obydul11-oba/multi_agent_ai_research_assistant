"""Agent registry of the runtime (blueprint Ch.9.5, tested in Appendix C).

Registered at start-up; a worker refuses an (id, version) it does not have, or whose manifest hash differs from the
published one (Ch.9.4 "Load").
"""
from agent_runtime.agents.base import BaseAgent
from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.registry.config import AgentConfig


class AgentRegistry:
    def __init__(self) -> None:
        self._items: dict[tuple[str, str], BaseAgent] = {}

    def register(self, cls: type[BaseAgent], config: AgentConfig) -> None:
        key = (config.id, config.version)
        if key in self._items:
            raise ValueError(f"duplicate agent registration {key}")
        self._items[key] = cls(config)

    def resolve(self, agent_id: str, version: str, manifest_sha256: str) -> BaseAgent:
        agent = self._items.get((agent_id, version))
        if agent is None:
            raise AgentError(ErrorClass.INTERNAL, "AGENT_VERSION_UNAVAILABLE",
                             f"{agent_id}@{version} is not deployed")
        if agent.config.sha256() != manifest_sha256:
            raise AgentError(ErrorClass.INTERNAL, "MANIFEST_MISMATCH",
                             "deployed manifest differs from the published version")
        return agent

    def manifests(self) -> list[dict]:
        return [a.config.model_dump(mode="json") | {
            "manifest_sha256": a.config.sha256(),
            "input_schema": a.input_model.model_json_schema(),
            "output_schema": a.output_model.model_json_schema()}
            for a in self._items.values()]
