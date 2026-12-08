"""Builds the configured scholarly source (``SCHOLARLY_PROVIDER``: ``fake`` or ``live``)."""
from typing import Any, Protocol

from agent_runtime.scholarly.base import MemoryLimiter, RedisLimiter, Work


class Scholarly(Protocol):
    async def search(self, query: str, from_year: int | None = None, to_year: int | None = None,
                     open_access_only: bool = False, limit: int = 20) -> tuple[list[Work], list[str]]: ...
    async def by_doi(self, doi: str) -> tuple[str | None, Work | None]: ...
    async def by_title(self, title: str, provider: str, limit: int = 5) -> list[Work]: ...
    async def aclose(self) -> None: ...


def create_scholarly(settings, redis: Any = None) -> Scholarly:
    if settings.scholarly_provider == "live":
        from agent_runtime.scholarly.live import LiveScholarly
        return LiveScholarly(limiter=RedisLimiter(redis) if redis is not None else MemoryLimiter(),
                             openalex_key=settings.openalex_api_key, mailto=settings.crossref_mailto,
                             openalex_daily_searches=settings.openalex_daily_searches)
    from agent_runtime.scholarly.fake import FakeScholarly
    return FakeScholarly()
