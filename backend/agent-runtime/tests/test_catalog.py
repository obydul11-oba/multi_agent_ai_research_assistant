"""Catalog checks that CI runs before publishing (blueprint Ch.9.4 "CI: schema checks, unit tests")."""
import json

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from pydantic import ValidationError

from agent_runtime.agents.academic_writing import AcademicWritingInput
from agent_runtime.agents.critical_reviewer import CriticalReviewerInput
from agent_runtime.agents.literature_review import LiteratureReviewInput
from agent_runtime.agents.research_discovery import ResearchDiscoveryInput
from agent_runtime.catalog import manifests as m
from agent_runtime.catalog import publish as pub
from agent_runtime.catalog.service_token import AUDIENCE, mint
from agent_runtime.registry.config import AgentConfig
from agent_runtime.tools.catalog import TOOLS_BY_ID

AGENT_IDS = {"research-discovery", "literature-review", "research-gap", "question-hypothesis", "methodology",
             "dataset-discovery", "statistical-analysis", "academic-writing", "critical-reviewer"}

# Ch.16.4 agent-tool permission matrix, verbatim. RD discovery, LR literature, RG gap, QH question,
# ME methodology, DD dataset, SA statistics, AW writing, CR reviewer.
MATRIX = {
    "academic_search": {"RD", "RG", "ME", "CR"},
    "web_search": {"RD", "DD"},
    "pdf_reader": {"LR", "RG", "CR"},
    "pdf_table_extractor": {"LR", "SA", "CR"},
    "knowledge_search": {"RD", "LR", "RG", "QH", "ME", "DD", "SA", "AW", "CR"},
    "citation_lookup": {"RD", "LR", "RG", "ME", "DD", "AW", "CR"},
    "doi_validator": {"RD", "DD", "CR"},
    "reference_formatter": {"RD", "LR", "AW"},
    "dataset_search": {"DD"},
    "statistical_compute": {"SA"},
    "data_visualization": {"SA"},
}
ABBREV = {"RD": "research-discovery", "LR": "literature-review", "RG": "research-gap", "QH": "question-hypothesis",
          "ME": "methodology", "DD": "dataset-discovery", "SA": "statistical-analysis", "AW": "academic-writing",
          "CR": "critical-reviewer"}


@pytest.fixture(scope="module")
def loaded():
    return {x.config.id: x for x in m.load_manifests()}


def test_all_nine_agents_have_valid_manifests(loaded):
    assert set(loaded) == AGENT_IDS
    vocab = m.load_vocabulary()
    assert [p for x in loaded.values() for p in m.problems(x, vocab)] == []


def test_tool_grants_match_the_blueprint_matrix(loaded):
    for tool, holders in MATRIX.items():
        granted = {a for a, x in loaded.items() if tool in x.config.tools}
        assert granted == {ABBREV[h] for h in holders}, tool
    assert set(MATRIX) == set(TOOLS_BY_ID)


def test_literature_review_manifest_matches_blueprint_9_3(loaded):
    c = loaded["literature-review"].config
    assert c.capabilities == ["literature.summarize", "literature.compare", "literature.synthesize"]
    assert c.tools == {"knowledge_search": 10, "pdf_reader": 10, "pdf_table_extractor": 10,
                       "citation_lookup": 20, "reference_formatter": 5}
    assert (c.model.model_alias, c.model.temperature, c.model.max_output_tokens) == ("reasoning", 0.2, 8000)
    assert c.execution.model_dump() == {"timeout_s": 600, "max_attempts": 3, "max_tool_rounds": 4,
                                        "max_repairs": 1, "token_budget": 250000}
    assert loaded["literature-review"].task_types == ["SUMMARIZE_LITERATURE", "COMPARE_LITERATURE"]


def test_manifest_hash_is_stable_and_covers_instructions(loaded):
    c = loaded["research-gap"].config
    assert c.sha256() == AgentConfig.model_validate(c.model_dump()).sha256()
    changed = c.model_copy(update={"instructions": c.instructions + " "})
    assert changed.sha256() != c.sha256()
    assert len(c.sha256()) == 64


def test_problems_are_reported(loaded):
    vocab = m.load_vocabulary()
    bad = loaded["methodology"].model_copy(deep=True)
    bad.config.capabilities.append("mind.reading")
    bad.config.tools["shell_exec"] = 1
    bad.task_types.append("TAKE_OVER_WORLD")
    found = m.problems(bad, vocab)
    assert any("mind.reading" in p for p in found)
    assert any("shell_exec" in p for p in found)
    assert any("TAKE_OVER_WORLD" in p for p in found)


def test_literature_review_input_schema_is_appendix_e():
    schema = LiteratureReviewInput.model_json_schema()
    assert schema["additionalProperties"] is False
    assert schema["required"] == ["question", "document_ids"]
    assert schema["properties"]["document_ids"]["maxItems"] == 30
    assert schema["properties"]["dimensions"]["default"] == ["methodology", "dataset", "results", "limitations"]


def test_every_output_schema_extends_agent_output():
    for agent_id, (_, output_model) in m.AGENT_SCHEMAS.items():
        required = output_model.model_json_schema()["required"]
        assert {"summary", "claims", "limitations"} <= set(required), agent_id


@pytest.mark.parametrize("model,data", [
    (ResearchDiscoveryInput, {"max_results": 5}),
    (ResearchDiscoveryInput, {"query": "rice", "from_year": 2024, "to_year": 2020}),
    (AcademicWritingInput, {"section_type": "ABSTRACT"}),
    (CriticalReviewerInput, {"review_focus": ["methods"]}),
    (LiteratureReviewInput, {"question": "How do methods compare?", "document_ids": [], "extra": 1}),
])
def test_input_models_reject_incomplete_input(model, data):
    with pytest.raises(ValidationError):
        model.model_validate(data)


def test_payloads_carry_schemas_and_hash(loaded):
    p = m.agent_payload(loaded["research-gap"])
    assert p["manifestSha256"] == loaded["research-gap"].config.sha256()
    assert p["prerequisites"][0]["anyOf"] == [{"type": "READY_DOCUMENTS", "minimum": 5}]
    assert "anyOf" not in m.agent_payload(loaded["research-discovery"])["prerequisites"][0]
    assert "summary" in p["outputSchema"]["required"]
    assert {t["id"] for t in m.tool_payloads()} == set(TOOLS_BY_ID)
    web = next(t for t in m.tool_payloads() if t["id"] == "web_search")
    assert web["enabled"] is False  # O-3: no licensed web search provider yet


def test_committed_contract_schemas_are_up_to_date(tmp_path, loaded):
    pub.export_schemas(list(loaded.values()), tmp_path)
    committed = m.REPO_ROOT / "contracts" / "agents"
    for generated in tmp_path.rglob("*.json"):
        target = committed / generated.relative_to(tmp_path)
        assert target.exists(), f"missing {target}; run publish --export-schemas ../../contracts/agents"
        assert json.loads(target.read_text()) == json.loads(generated.read_text()), f"stale {target}"


def _key_pair():
    key = ec.generate_private_key(ec.SECP256R1())
    private = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                serialization.NoEncryption()).decode()
    public = key.public_key().public_bytes(serialization.Encoding.PEM,
                                           serialization.PublicFormat.SubjectPublicKeyInfo).decode()
    return private, public


def test_service_token_is_short_lived_es256():
    private, public = _key_pair()
    token = mint(private, "ci-publisher", ["catalog:publish"])
    assert jwt.get_unverified_header(token)["alg"] == "ES256"
    claims = jwt.decode(token, public, algorithms=["ES256"], audience=AUDIENCE)
    assert claims["iss"] == "ci-publisher" and claims["scope"] == "catalog:publish"
    assert 0 < claims["exp"] - claims["iat"] <= 300


def test_publish_sends_tools_then_agents_then_activation(loaded):
    calls = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append((request.method, request.url.path))
        body = json.loads(request.content)
        if request.url.path.endswith("tool-manifests"):
            return httpx.Response(200, json={"created": len(body["tools"]), "updated": 0, "unchanged": 0})
        if request.url.path.endswith("agent-manifests"):
            return httpx.Response(200, json={"results": [{"id": a["id"], "outcome": "CREATED"} for a in body["agents"]]})
        return httpx.Response(200, json={"agentId": "x", "enabled": True})

    client = httpx.Client(base_url="http://core", transport=httpx.MockTransport(handler))
    report = pub.publish(client, list(loaded.values()), activate=True)
    assert calls[0] == ("POST", "/internal/v1/admin/tool-manifests")
    assert calls[1] == ("POST", "/internal/v1/admin/agent-manifests")
    assert {c[1] for c in calls[2:]} == {f"/internal/v1/admin/agents/{a}/activate" for a in AGENT_IDS}
    assert len(report["activated"]) == 9
