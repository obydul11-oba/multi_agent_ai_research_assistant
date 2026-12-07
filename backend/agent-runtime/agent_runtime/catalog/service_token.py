"""Short-lived service JWTs for calls into the Core internal API (blueprint Ch.19.6).

ES256 with one key pair per calling service: the caller holds the private key, the Core holds the public key and
accepts only ``aud=core-internal`` tokens from known issuers, valid for at most five minutes.
"""
import time
import uuid
from pathlib import Path

import jwt

AUDIENCE = "core-internal"
LIFETIME_S = 120


def mint(private_key_pem: str, issuer: str, scopes: list[str], lifetime_s: int = LIFETIME_S) -> str:
    now = int(time.time())
    claims = {
        "iss": issuer,
        "sub": issuer,
        "aud": AUDIENCE,
        "iat": now,
        "exp": now + lifetime_s,
        "jti": str(uuid.uuid4()),
        "scope": " ".join(scopes),
    }
    return jwt.encode(claims, private_key_pem, algorithm="ES256")


def mint_from_file(key_file: Path, issuer: str, scopes: list[str]) -> str:
    return mint(key_file.read_text(), issuer, scopes)
