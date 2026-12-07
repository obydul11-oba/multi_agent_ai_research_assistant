"""Runtime API: health, manifest listing, service-token checks (blueprint Ch.7.2, Ch.19.6)."""
import time

import jwt
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.testclient import TestClient

from agent_runtime.api.app import create_app
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.settings import Settings


def keypair():
    key = ec.generate_private_key(ec.SECP256R1())
    private = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                serialization.NoEncryption()).decode()
    public = key.public_key().public_bytes(serialization.Encoding.PEM,
                                           serialization.PublicFormat.SubjectPublicKeyInfo).decode()
    return private, public


PRIVATE, PUBLIC = keypair()
OTHER_PRIVATE, _ = keypair()


def token(private=PRIVATE, iss="core-api", aud="agent-runtime", lifetime=120, iat_offset=0, alg="ES256"):
    now = int(time.time()) + iat_offset
    key = private if alg == "ES256" else "0123456789abcdef0123456789abcdef"
    return jwt.encode({"iss": iss, "sub": iss, "aud": aud, "iat": now, "exp": now + lifetime}, key, algorithm=alg)


@pytest.fixture(scope="module")
def client():
    return TestClient(create_app(Settings(core_api_public_key=PUBLIC)))


def test_health_is_open_and_ready_lists_deployed_agents(client):
    assert client.get("/internal/v1/health/live").json() == {"status": "UP"}
    ready = client.get("/internal/v1/health/ready")
    assert ready.status_code == 200 and ready.json()["agents"] >= 1 and ready.json()["llmProvider"] == "fake"
    empty = TestClient(create_app(Settings(), registry=AgentRegistry()))
    assert empty.get("/internal/v1/health/ready").status_code == 503


def test_manifests_need_a_core_service_token(client):
    r = client.get("/internal/v1/manifests", headers={"Authorization": f"Bearer {token()}"})
    assert r.status_code == 200
    lr = next(m for m in r.json()["items"] if m["id"] == "literature-review")
    assert len(lr["manifest_sha256"]) == 64 and "summary" in lr["output_schema"]["required"]


@pytest.mark.parametrize("bad", [
    None,
    token(private=OTHER_PRIVATE),          # forged signature
    token(iss="ci-publisher"),             # wrong issuer
    token(aud="core-internal"),            # meant for the Core, replayed here
    token(lifetime=3600),                  # too long-lived
    token(iat_offset=-1000),               # expired
    token(alg="HS256"),                    # algorithm confusion
    "not-a-jwt",
])
def test_bad_tokens_are_refused(client, bad):
    headers = {} if bad is None else {"Authorization": f"Bearer {bad}"}
    r = client.get("/internal/v1/manifests", headers=headers)
    assert r.status_code == 401
    assert r.json()["detail"]["code"] == "UNAUTHENTICATED"


def test_without_a_configured_key_everything_is_refused():
    c = TestClient(create_app(Settings(core_api_public_key=None)))
    assert c.get("/internal/v1/manifests", headers={"Authorization": f"Bearer {token()}"}).status_code == 401
