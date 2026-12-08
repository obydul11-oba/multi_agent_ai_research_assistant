"""Builds the runtime's AgentRegistry from the manifests and the agent classes deployed in this image.

An agent becomes runnable here when its class is added to :data:`AGENT_CLASSES` (Ch.9.6 step 4). Manifests without
a class are published to the catalog but cannot be executed by this runtime yet; the worker reports
AGENT_VERSION_UNAVAILABLE for them rather than guessing.
"""
from agent_runtime.agents.academic_writing import AcademicWritingAgent
from agent_runtime.agents.base import BaseAgent
from agent_runtime.agents.critical_reviewer import CriticalReviewerAgent
from agent_runtime.agents.dataset_discovery import DatasetDiscoveryAgent
from agent_runtime.agents.literature_review import LiteratureReviewAgent
from agent_runtime.agents.methodology import MethodologyAgent
from agent_runtime.agents.question_hypothesis import QuestionHypothesisAgent
from agent_runtime.agents.research_discovery import ResearchDiscoveryAgent
from agent_runtime.agents.research_gap import ResearchGapAgent
from agent_runtime.agents.statistical_analysis import StatisticalAnalysisAgent
from agent_runtime.catalog.manifests import load_manifests
from agent_runtime.registry.agent_registry import AgentRegistry

#: agent id -> class. Grows unit by unit (U12 discovery, U14 gap, U18-U20 the rest).
AGENT_CLASSES: dict[str, type[BaseAgent]] = {
    "literature-review": LiteratureReviewAgent,
    "research-discovery": ResearchDiscoveryAgent,
    "research-gap": ResearchGapAgent,
    "question-hypothesis": QuestionHypothesisAgent,
    "methodology": MethodologyAgent,
    "dataset-discovery": DatasetDiscoveryAgent,
    "statistical-analysis": StatisticalAnalysisAgent,
    "academic-writing": AcademicWritingAgent,
    "critical-reviewer": CriticalReviewerAgent,
}


def build_agent_registry() -> AgentRegistry:
    registry = AgentRegistry()
    for manifest in load_manifests():
        cls = AGENT_CLASSES.get(manifest.config.id)
        if cls is not None:
            registry.register(cls, manifest.config)
    return registry
