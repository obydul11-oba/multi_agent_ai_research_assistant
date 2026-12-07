"""Client of the Core's internal API for workers (blueprint Ch.19.4-19.7). Data layer: HTTP only, no decisions.

Every call carries a fresh service token (ES256, ``iss=agent-runtime``, ``aud=core-internal``); attempt-scoped calls
also carry the grant from the claim (``X-Execution-Grant``). A 409 on a callback means the attempt was superseded
(another attempt or a finished execution): the worker must stop (Ch.19.7). Results are retried with backoff for up
to ten minutes on network errors and 5xx; after that the worker leaves the stream message unacknowledged.
"""
import asyncio
import random
import time
from dataclasses import dataclass
from typing import Any

import httpx

from agent_runtime.core.service_token import mint
from agent_runtime.schemas.common import ExecutionSpec, Passage

ISSUER = "agent-runtime"
GRANT_HEADER = "X-Execution-Grant"


class Superseded(Exception):
    """409 on an attempt callback: this attempt is no longer current. Stop work."""


class CoreUnavailable(Exception):
    """The Core could not be reached or kept failing (network error or 5xx)."""


@dataclass(frozen=True)
class Claim:
    spec: ExecutionSpec
    grant: str
    user_answer: str | None
    resume_checkpoint_of: str | None


@dataclass(frozen=True)
class Heartbeat:
    cancel_requested: bool


class CoreClient:
    def __init__(self, base_url: str, private_key_pem: str, http: httpx.AsyncClient | None = None,
                 timeout_s: float = 10.0, sleep=asyncio.sleep):
        self._key = private_key_pem
        self._http = http or httpx.AsyncClient(base_url=base_url, timeout=timeout_s)
        self._sleep = sleep

    async def aclose(self) -> None:
        await self._http.aclose()

    # ---- calls ------------------------------------------------------------------------------------------------

    async def claim(self, execution_id: str, worker_id: str) -> Claim | None:
        """POST .../attempts. None on 409 (finished, cancelled or owned elsewhere: acknowledge and drop)."""
        r = await self._send("POST", f"/internal/v1/executions/{execution_id}/attempts", json={"workerId": worker_id})
        if r.status_code == 409 or r.status_code == 404:
            return None
        self._check(r)
        body = r.json()
        return Claim(spec=ExecutionSpec.model_validate(body["spec"]), grant=body["grantToken"],
                     user_answer=body.get("userAnswer"), resume_checkpoint_of=body.get("resumeCheckpointOf"))

    async def heartbeat(self, spec: ExecutionSpec, grant: str) -> Heartbeat:
        r = await self._attempt(spec, grant, "heartbeat", None)
        return Heartbeat(cancel_requested=bool(r.json().get("cancelRequested")))

    async def event(self, spec: ExecutionSpec, grant: str, event_type: str, data: dict) -> None:
        await self._attempt(spec, grant, "events", {"type": event_type, "data": data})

    async def tool_logs(self, spec: ExecutionSpec, grant: str, items: list[dict]) -> None:
        if items:
            await self._attempt(spec, grant, "tool-logs", {"items": items})

    async def usage(self, spec: ExecutionSpec, grant: str, items: list[dict]) -> None:
        if items:
            await self._attempt(spec, grant, "usage", {"items": items})

    async def search_knowledge(self, spec: ExecutionSpec, grant: str, queries: list[str],
                               limit: int = 20) -> list[Passage]:
        r = await self._send("POST", f"/internal/v1/executions/{spec.execution_id}/knowledge/search",
                             json={"queries": queries[:5], "limit": limit}, grant=grant)
        if r.status_code == 409:
            raise Superseded("attempt is no longer running")
        self._check(r)
        return [Passage.model_validate(p) for p in r.json()["passages"]]

    async def deliver_result(self, spec: ExecutionSpec, grant: str, body: dict, window_s: float = 600.0) -> str:
        """POST .../result, retried with backoff on network errors and 5xx for up to ``window_s`` (Ch.19.7).

        Returns the execution status the Core reports. Raises Superseded on 409, CoreUnavailable when the window
        is spent (the caller must then not acknowledge the stream message).
        """
        deadline = time.monotonic() + window_s
        delay = 1.0
        while True:
            try:
                r = await self._attempt(spec, grant, "result", body)
                return r.json().get("status", "")
            except CoreUnavailable:
                if time.monotonic() + delay > deadline:
                    raise
                await self._sleep(delay * (0.8 + 0.4 * random.random()))
                delay = min(delay * 2, 60.0)

    # ---- plumbing ---------------------------------------------------------------------------------------------

    async def _attempt(self, spec: ExecutionSpec, grant: str, what: str, body: dict | None) -> httpx.Response:
        r = await self._send("POST", f"/internal/v1/executions/{spec.execution_id}/attempts/{spec.attempt_no}/{what}",
                             json=body, grant=grant)
        if r.status_code == 409:
            raise Superseded(f"{what}: attempt {spec.attempt_no} is no longer current")
        self._check(r)
        return r

    async def _send(self, method: str, path: str, json: Any = None, grant: str | None = None) -> httpx.Response:
        headers = {"Authorization": f"Bearer {mint(self._key, ISSUER, [])}"}
        if grant:
            headers[GRANT_HEADER] = grant
        try:
            return await self._http.request(method, path, json=json, headers=headers)
        except httpx.HTTPError as e:   # connection refused, timeout, ...
            raise CoreUnavailable(f"{method} {path}: {type(e).__name__}") from e

    @staticmethod
    def _check(r: httpx.Response) -> None:
        if r.status_code >= 500:
            raise CoreUnavailable(f"{r.request.method} {r.request.url.path}: {r.status_code}")
        if r.status_code >= 400:
            code = ""
            try:
                code = r.json().get("code", "")
            except ValueError:
                pass
            raise RuntimeError(f"Core refused {r.request.method} {r.request.url.path}: {r.status_code} {code}")
