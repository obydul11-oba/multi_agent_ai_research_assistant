"""Service-token check for Core -> runtime calls (blueprint Ch.19.6).

Mirror of the Core's InternalJwtDecoder: ES256 only, issuer ``core-api`` with its configured public key,
``aud=agent-runtime``, current, and valid for at most five minutes. No key configured means every call is refused.
"""
from typing import Annotated

import jwt
from fastapi import Depends, Header, HTTPException, Request

from agent_runtime.settings import Settings

CORE_ISSUER = "core-api"
MAX_LIFETIME_S = 300
LEEWAY_S = 30


def _problem(status: int, code: str, detail: str) -> HTTPException:
    return HTTPException(status_code=status, detail={"type": f"urn:rw:error:{code}", "status": status,
                                                     "code": code, "detail": detail})


def verify(token: str, settings: Settings) -> dict:
    if not settings.core_api_public_key:
        raise _problem(401, "UNAUTHENTICATED", "no Core public key is configured")
    try:
        claims = jwt.decode(token, settings.core_api_public_key, algorithms=["ES256"],
                            audience=settings.runtime_service_audience, issuer=CORE_ISSUER, leeway=LEEWAY_S,
                            options={"require": ["exp", "iat", "iss", "aud"]})
    except jwt.PyJWTError as e:
        raise _problem(401, "UNAUTHENTICATED", f"invalid service token: {type(e).__name__}") from e
    if claims["exp"] - claims["iat"] > MAX_LIFETIME_S:
        raise _problem(401, "UNAUTHENTICATED", "service token lifetime too long")
    return claims


def require_service_token(request: Request, authorization: Annotated[str | None, Header()] = None) -> dict:
    if not authorization or not authorization.startswith("Bearer "):
        raise _problem(401, "UNAUTHENTICATED", "a service token is required")
    return verify(authorization.removeprefix("Bearer ").strip(), request.app.state.settings)


ServiceCaller = Annotated[dict, Depends(require_service_token)]
