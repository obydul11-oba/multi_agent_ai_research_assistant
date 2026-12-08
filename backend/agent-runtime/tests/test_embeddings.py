"""Embedders and the runtime embeddings endpoint (blueprint Ch.15.4, Ch.19.4, Ch.23.2)."""
import asyncio
import math

from fastapi.testclient import TestClient

from agent_runtime.api.app import create_app
from agent_runtime.embeddings.base import DIMENSIONS, CachingEmbedder
from agent_runtime.embeddings.factory import create_embedder
from agent_runtime.embeddings.fake import MODEL, FakeEmbedder, vector
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.settings import Settings
from tests.test_api import PUBLIC, token


def cosine(a, b):
    return sum(x * y for x, y in zip(a, b, strict=True))


def test_fake_vectors_are_deterministic_unit_length_and_lexically_meaningful():
    a = vector("rice blast resistance in irrigated fields")
    assert len(a) == DIMENSIONS and math.isclose(math.sqrt(sum(x * x for x in a)), 1.0, rel_tol=1e-9)
    assert a == vector("Rice blast resistance in irrigated fields")
    near = cosine(a, vector("blast resistance of rice in fields"))
    far = cosine(a, vector("transformer language model benchmarks"))
    assert near > 0.4 > far
    assert math.isclose(sum(x * x for x in vector("")), 1.0)


def test_cache_calls_the_provider_once_per_text():
    class Counting:
        model = "m"

        def __init__(self):
            self.calls = []

        async def embed(self, texts):
            self.calls.append(list(texts))
            return [vector(t) for t in texts]

    inner = Counting()
    cache = CachingEmbedder(inner, max_entries=2)
    first = asyncio.run(cache.embed(["a", "b"]))
    again = asyncio.run(cache.embed(["b", "a"]))
    assert inner.calls == [["a", "b"]] and again == [first[1], first[0]]
    asyncio.run(cache.embed(["c"]))      # evicts "b", the least recently used
    asyncio.run(cache.embed(["a"]))
    assert inner.calls[-1] == ["c"]
    asyncio.run(cache.embed(["b"]))
    assert inner.calls[-1] == ["b"]


def test_factory_defaults_to_the_keyless_fake():
    e = create_embedder(Settings())
    assert e.model == MODEL and isinstance(e.inner, FakeEmbedder)


def test_embeddings_endpoint_needs_a_service_token_and_bounds_its_input():
    client = TestClient(create_app(Settings(core_api_public_key=PUBLIC), registry=AgentRegistry()))
    auth = {"Authorization": f"Bearer {token()}"}
    assert client.post("/internal/v1/embeddings", json={"texts": ["x"]}).status_code == 401
    r = client.post("/internal/v1/embeddings", json={"texts": ["rice blast", "rice blast"]}, headers=auth)
    body = r.json()
    assert r.status_code == 200 and body["model"] == MODEL and body["dimensions"] == 1024
    assert len(body["vectors"]) == 2 and body["vectors"][0] == body["vectors"][1]
    assert client.post("/internal/v1/embeddings", json={"texts": ["x"] * 65}, headers=auth).status_code == 422
    assert client.post("/internal/v1/embeddings", json={"texts": [" "]}, headers=auth).status_code == 422
    assert client.post("/internal/v1/embeddings", json={"texts": []}, headers=auth).status_code == 422


def test_embeddings_endpoint_reports_an_unavailable_model():
    class Broken:
        model = "bge"

        async def embed(self, texts):
            raise RuntimeError("model missing")

    client = TestClient(create_app(Settings(core_api_public_key=PUBLIC), registry=AgentRegistry(), embedder=Broken()))
    r = client.post("/internal/v1/embeddings", json={"texts": ["x"]}, headers={"Authorization": f"Bearer {token()}"})
    assert r.status_code == 503 and r.json()["code"] == "EMBEDDING_UNAVAILABLE"
