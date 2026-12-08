"""Outbound HTTP resilience for external providers (blueprint Ch.26.2).

- "LLM and tool HTTP: two in-call retries with jitter on 429 and 5xx" (:func:`get_with_retry`; the LLM SDKs retry
  on their own, ``llm_max_retries``).
- "Circuit breakers: per provider; open on sustained failure; fail fast with a clear message" (:class:`CircuitBreaker`).
  A breaker opens after ``failures`` consecutive failures, refuses calls for ``reset_s``, then lets one trial call
  through (half-open): success closes it, failure opens it again. Breakers are per process; each worker learns
  on its own, which is enough to stop hammering a provider that is down.
"""
import asyncio
import logging
import random
import time
from collections.abc import Awaitable, Callable

import httpx

log = logging.getLogger(__name__)

RETRY_STATUS = {429, 500, 502, 503, 504}


class CircuitOpen(Exception):
    """The provider failed repeatedly; calls are refused until the breaker lets a trial through."""

    def __init__(self, name: str, retry_in_s: float):
        super().__init__(f"{name} is unavailable after repeated failures; retry in {retry_in_s:.0f} s")
        self.name, self.retry_in_s = name, retry_in_s


class CircuitBreaker:
    def __init__(self, name: str, failures: int = 5, reset_s: float = 30.0,
                 clock: Callable[[], float] = time.monotonic):
        self.name, self.threshold, self.reset_s, self.clock = name, failures, reset_s, clock
        self.consecutive = 0
        self.opened_at: float | None = None
        self.trial = False

    @property
    def state(self) -> str:
        if self.opened_at is None:
            return "closed"
        return "half_open" if self.clock() - self.opened_at >= self.reset_s else "open"

    def before(self) -> None:
        """Raises :class:`CircuitOpen` unless a call may go out now."""
        state = self.state
        if state == "open" or (state == "half_open" and self.trial):
            raise CircuitOpen(self.name, max(0.0, self.reset_s - (self.clock() - (self.opened_at or 0))))
        if state == "half_open":
            self.trial = True

    def success(self) -> None:
        if self.opened_at is not None:
            log.info("circuit %s closed", self.name)
        self.consecutive, self.opened_at, self.trial = 0, None, False

    def failure(self) -> None:
        self.consecutive += 1
        if self.trial or self.consecutive >= self.threshold:
            if self.opened_at is None or self.trial:
                log.warning("circuit %s open after %d failure(s)", self.name, self.consecutive)
            self.opened_at, self.trial = self.clock(), False


_breakers: dict[str, CircuitBreaker] = {}
_defaults = {"failures": 5, "reset_s": 30.0}


def configure(failures: int, reset_s: float) -> None:
    """Process settings (``BREAKER_FAILURES``, ``BREAKER_RESET_S``) for breakers created afterwards."""
    _defaults.update(failures=failures, reset_s=reset_s)


def breaker(name: str) -> CircuitBreaker:
    """The process-wide breaker of a provider."""
    if name not in _breakers:
        _breakers[name] = CircuitBreaker(name, _defaults["failures"], _defaults["reset_s"])
    return _breakers[name]


def reset_breakers() -> None:
    _breakers.clear()


async def get_with_retry(http: httpx.AsyncClient, url: str, *, params: dict | None = None,
                         circuit: CircuitBreaker | None = None, retries: int = 2, base_delay_s: float = 0.25,
                         max_delay_s: float = 2.0,
                         sleep: Callable[[float], Awaitable[None]] | None = None) -> httpx.Response:
    """GET with up to ``retries`` retries on network errors, 429 and 5xx (full jitter; ``Retry-After`` honoured up
    to ``max_delay_s``). Returns the last response, whatever its status, for the caller to interpret; raises the last
    :class:`httpx.HTTPError` when no response came. A 4xx other than 429 counts as success for the breaker: the
    provider answered."""
    sleep = sleep or asyncio.sleep
    if circuit:
        circuit.before()
    for attempt in range(retries + 1):
        try:
            r = await http.get(url, params=params)
        except httpx.HTTPError:
            if attempt < retries:
                await sleep(_delay(attempt, None, base_delay_s, max_delay_s))
                continue
            if circuit:
                circuit.failure()
            raise
        if r.status_code in RETRY_STATUS:
            if attempt < retries:
                await sleep(_delay(attempt, r.headers.get("Retry-After"), base_delay_s, max_delay_s))
                continue
            if circuit:
                circuit.failure()
            return r
        if circuit:
            circuit.success()
        return r
    raise AssertionError("unreachable")


def _delay(attempt: int, retry_after: str | None, base: float, cap: float) -> float:
    if retry_after:
        try:
            return min(cap, max(0.0, float(retry_after)))
        except ValueError:
            pass
    return random.uniform(0, min(cap, base * (2 ** attempt)))
