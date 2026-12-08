"""Tool registry and permission-checking gateway (blueprint Ch.16.6, tested in Appendix C).

Every tool call from every agent passes through ToolGateway.invoke (ADR-009). Effective permission is the
intersection of the agent manifest and the grant in the ExecutionSpec; the lower budget wins. The project id given
to a tool comes from the platform, never from the model.
"""
import asyncio
import hashlib
import json
import time
from collections import Counter
from collections.abc import Awaitable, Callable
from dataclasses import dataclass

from pydantic import BaseModel, ValidationError

from agent_runtime.errors import AgentError, ErrorClass
from agent_runtime.schemas.common import ExecutionSpec


@dataclass(frozen=True)
class ToolContext:
    execution_id: str
    project_id: str  # injected by the platform, never by the model


@dataclass(frozen=True)
class Tool:
    id: str
    description: str
    input_model: type[BaseModel]
    output_model: type[BaseModel]
    handler: Callable[[ToolContext, BaseModel], Awaitable[BaseModel]]
    timeout_s: float = 20.0


class ToolRegistry:
    def __init__(self) -> None:
        self._tools: dict[str, Tool] = {}

    def register(self, tool: Tool) -> None:
        if tool.id in self._tools:
            raise ValueError(f"duplicate tool {tool.id}")
        self._tools[tool.id] = tool

    def get(self, tool_id: str) -> Tool | None:
        return self._tools.get(tool_id)

    def with_tools(self, *tools: Tool) -> "ToolRegistry":
        """A copy with attempt-bound tools added (e.g. knowledge_search, which needs that attempt's grant)."""
        copy = ToolRegistry()
        copy._tools = dict(self._tools)
        for tool in tools:
            copy._tools[tool.id] = tool
        return copy


class ToolGateway:
    """Every tool call from every agent passes through invoke()."""

    def __init__(self, registry: ToolRegistry, agent_tools: dict[str, int],
                 spec: ExecutionSpec, used: dict[str, int], log: Callable[[dict], None]):
        # Effective permission = manifest AND grant; the lower budget wins.
        self.allowed = {t: min(n, spec.granted_tools[t])
                        for t, n in agent_tools.items() if t in spec.granted_tools}
        self.registry, self.spec, self.log = registry, spec, log
        self.used = Counter(used)

    def schemas(self) -> list[dict]:
        return [{"name": t.id, "description": t.description,
                 "parameters": t.input_model.model_json_schema()}
                for i in self.allowed if (t := self.registry.get(i))]

    async def invoke(self, call_id: str, tool_id: str, arguments: dict) -> dict:
        """Returns a result envelope. Tool failures are data for the model;
        only the engine decides whether the execution fails."""
        started = time.monotonic()

        def done(outcome: str, **body) -> dict:
            self.log({"execution_id": self.spec.execution_id, "call_id": call_id,
                      "tool_id": tool_id, "outcome": outcome,
                      "args_digest": hashlib.sha256(
                          json.dumps(arguments, sort_keys=True).encode()).hexdigest(),
                      "latency_ms": int((time.monotonic() - started) * 1000)})
            return {"outcome": outcome, **body}

        tool = self.registry.get(tool_id)
        if tool is None or tool_id not in self.allowed:
            return done("DENIED", error="tool is not permitted for this execution")
        if self.used[tool_id] >= self.allowed[tool_id]:
            return done("DENIED", error="call budget exhausted")
        self.used[tool_id] += 1
        try:
            args = tool.input_model.model_validate(arguments)
        except ValidationError as exc:
            return done("INVALID_INPUT", error=exc.errors(include_url=False, include_context=False))
        ctx = ToolContext(self.spec.execution_id, self.spec.project_id)
        try:
            async with asyncio.timeout(tool.timeout_s):
                raw = await tool.handler(ctx, args)
            result = tool.output_model.model_validate(raw.model_dump())
        except TimeoutError:
            return done("TIMEOUT", error=f"exceeded {tool.timeout_s}s")
        except ValidationError:
            return done("INVALID_OUTPUT", error="tool returned an unexpected shape")
        except AgentError as exc:
            if exc.error_class == ErrorClass.POLICY:
                raise
            if exc.error_class == ErrorClass.INPUT:   # a call the model can correct: say what to change
                return done("ERROR", error=exc.code, detail=str(exc)[:300])
            return done("ERROR", error=exc.code)
        except Exception:  # adapter bug or network failure
            return done("ERROR", error="tool failed")
        return done("OK", data=result.model_dump(mode="json"))
