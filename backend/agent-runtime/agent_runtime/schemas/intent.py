"""Intent Analyzer contract (blueprint Ch.8.1, Ch.19.4 ``POST /internal/v1/intent/analyze``).

JSON field names are camelCase, as in the blueprint's examples; Python attributes are snake_case.
``IntentAnalysis`` is the structured output asked of the model. It rates agents as a list (``ratings``) because a
closed schema cannot express a map keyed by agent id; the response to the Core turns it into the blueprint's
``relevance`` and ``rationales`` maps.
"""
from typing import Any

from pydantic import BaseModel, ConfigDict, Field
from pydantic.alias_generators import to_camel

REQUEST_TEXT_MAX = 4000
RATIONALE_MAX = 300


class Camel(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, extra="forbid")


class AgentCard(Camel):
    agent_id: str = Field(min_length=1, max_length=100)
    description: str = Field(default="", max_length=1000)
    capabilities: list[str] = Field(default_factory=list, max_length=50)
    task_types: list[str] = Field(default_factory=list, max_length=50)


class IntentRequest(Camel):
    request_text: str = Field(min_length=1, max_length=REQUEST_TEXT_MAX)
    project_context: dict[str, Any] = Field(default_factory=dict)
    agents: list[AgentCard] = Field(default_factory=list, max_length=50)


class WeightedCapability(Camel):
    capability: str
    weight: float = Field(ge=0, le=1)


class RequiredDocuments(Camel):
    minimum: int = Field(ge=0)
    kind: str


class Dependency(Camel):
    before: str
    needs: str


class Intent(Camel):
    domain: str | None = None
    user_intent: str | None = None
    secondary_intents: list[str] = Field(default_factory=list)
    tasks: list[str] = Field(default_factory=list)
    required_capabilities: list[WeightedCapability] = Field(default_factory=list)
    project_context_used: list[str] = Field(default_factory=list)
    required_documents: RequiredDocuments | None = None
    dependencies: list[Dependency] = Field(default_factory=list)
    expected_output: str = ""
    ambiguities: list[str] = Field(default_factory=list)
    in_scope: bool = True
    #: Additive: one sentence for the researcher when ``in_scope`` is false (Ch.8.1 "a short explanation").
    out_of_scope_reason: str | None = None


class AgentRating(Camel):
    agent_id: str
    relevance: int = Field(ge=0, le=3)   # ordinal: 0 unrelated, 1 tangential, 2 useful, 3 directly asked for
    rationale: str = ""


class IntentAnalysis(Camel):
    """What the model returns."""
    model_config = ConfigDict(title="IntentAnalysis")
    intent: Intent
    ratings: list[AgentRating] = Field(default_factory=list)


class Usage(Camel):
    provider: str
    model: str
    input_tokens: int
    output_tokens: int
    latency_ms: int


class IntentResponse(Camel):
    """What the Core receives (Ch.8.1 output schema, plus the call's token usage for ``llm_usage``)."""
    intent: Intent
    relevance: dict[str, int]
    rationales: dict[str, str]
    usage: Usage | None = None
