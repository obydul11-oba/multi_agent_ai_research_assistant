"""Scholarly metadata sources (blueprint Ch.16.2-16.3, Ch.24.4): shared record shape, errors, limiter and cache.

Data layer: HTTP clients for OpenAlex, Crossref, DataCite and doi.org live here; the tool adapters
(``agent_runtime.tools``) turn their records into the published tool schemas.
"""
import asyncio
import re
import time
import unicodedata
from collections import OrderedDict
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from typing import Any, Protocol

#: Prefixes and venue words of preprint servers (Ch.24.5 "preprint-published links").
PREPRINT_DOI_PREFIXES = ("10.48550/", "10.1101/", "10.21203/", "10.2139/", "10.20944/", "10.31219/", "10.36227/")
PREPRINT_VENUE = re.compile(r"(?i)\b(arxiv|biorxiv|medrxiv|ssrn|preprints?|research square|chemrxiv|osf)\b")


@dataclass
class Work:
    """One bibliographic record exactly as a provider returned it."""
    provider: str
    record_id: str
    title: str
    authors: list[str] = field(default_factory=list)
    year: int | None = None
    venue: str | None = None
    doi: str | None = None
    url: str | None = None
    abstract: str | None = None
    open_access: bool | None = None
    citation_count: int | None = None
    external_ids: dict[str, str] = field(default_factory=dict)
    retracted: bool | None = None          # None: the provider does not say

    @property
    def preprint(self) -> bool:
        return is_preprint(self.doi, self.venue)


def is_preprint(doi: str | None, venue: str | None) -> bool:
    return bool((doi and doi.lower().startswith(PREPRINT_DOI_PREFIXES)) or (venue and PREPRINT_VENUE.search(venue)))


class ScholarlyUnavailable(Exception):
    """Network failure, 5xx, 429 or a spent budget: the answer is unknown, never "not found" (Ch.24.4)."""


def normalise_doi(doi: str | None) -> str | None:
    if not doi:
        return None
    d = doi.strip()
    d = re.sub(r"(?i)^(https?://(dx\.)?doi\.org/|doi:\s*)", "", d)
    return d.lower() or None


def fingerprint(title: str | None) -> str:
    """Same rule as the Core's TitleFingerprint: accents removed, lower case, letters and digits, single spaces."""
    t = unicodedata.normalize("NFKD", title or "")
    t = "".join(ch for ch in t if not unicodedata.combining(ch)).lower()
    return " ".join(re.sub(r"[^\w]+|_", " ", t).split())


def family_name(author: str | None) -> str:
    """Last word of a display name, or the part before the comma in "Family, Given"."""
    if not author:
        return ""
    if "," in author:
        return fingerprint(author.split(",")[0])
    parts = author.split()
    return fingerprint(parts[-1]) if parts else ""


# ---- rate limiting (Ch.16.1 "token bucket in Redis per tool and provider") ---------------------------------------

class Limiter(Protocol):
    async def acquire(self, key: str, per_second: int) -> None: ...
    async def spend(self, key: str, daily_limit: int) -> bool: ...


class MemoryLimiter:
    """Fixed one-second windows in process; used in tests and when Redis is not configured."""

    def __init__(self, clock: Callable[[], float] = time.time, sleep: Callable[[float], Awaitable[None]] = asyncio.sleep):
        self.clock, self.sleep = clock, sleep
        self.windows: dict[tuple[str, int], int] = {}
        self.days: dict[tuple[str, str], int] = {}

    async def acquire(self, key: str, per_second: int) -> None:
        while True:
            now = self.clock()
            window = (key, int(now))
            self.windows[window] = self.windows.get(window, 0) + 1
            if self.windows[window] <= per_second:
                return
            await self.sleep(int(now) + 1 - now)

    async def spend(self, key: str, daily_limit: int) -> bool:
        day = (key, time.strftime("%Y-%m-%d", time.gmtime(self.clock())))
        self.days[day] = self.days.get(day, 0) + 1
        return self.days[day] <= daily_limit


class RedisLimiter:
    """The same windows shared by every worker process through Redis (INCR + EXPIRE)."""

    def __init__(self, redis: Any, prefix: str = "rw:scholarly"):
        self.redis, self.prefix = redis, prefix

    async def acquire(self, key: str, per_second: int) -> None:
        while True:
            now = time.time()
            k = f"{self.prefix}:rate:{key}:{int(now)}"
            n = await self.redis.incr(k)
            if n == 1:
                await self.redis.expire(k, 2)
            if n <= per_second:
                return
            await asyncio.sleep(int(now) + 1 - now)

    async def spend(self, key: str, daily_limit: int) -> bool:
        k = f"{self.prefix}:day:{key}:{time.strftime('%Y-%m-%d', time.gmtime())}"
        n = await self.redis.incr(k)
        if n == 1:
            await self.redis.expire(k, 2 * 86_400)
        return n <= daily_limit


class TtlCache:
    """Small in-process cache for lookups and searches (Ch.16.3 "cache")."""

    def __init__(self, ttl_s: float = 86_400, max_entries: int = 5_000, clock: Callable[[], float] = time.monotonic):
        self.ttl_s, self.max_entries, self.clock = ttl_s, max_entries, clock
        self.items: OrderedDict[Any, tuple[float, Any]] = OrderedDict()

    def get(self, key: Any) -> Any:
        hit = self.items.get(key)
        if hit is None or hit[0] < self.clock():
            self.items.pop(key, None)
            return None
        self.items.move_to_end(key)
        return hit[1]

    def put(self, key: Any, value: Any) -> None:
        self.items[key] = (self.clock() + self.ttl_s, value)
        self.items.move_to_end(key)
        while len(self.items) > self.max_entries:
            self.items.popitem(last=False)
