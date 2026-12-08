"""Embedding providers (blueprint Ch.15.4, Ch.22.1 "Embedding", Ch.23.2). Data layer: vectors only, no decisions.

Every vector has 1024 dimensions (the schema's ``vector(1024)``) and is L2-normalised, so cosine distance in pgvector
equals ``1 - dot``. The model name is stored with every vector (Ch.23.2 "record it with every vector").
"""
import hashlib
from collections import OrderedDict
from typing import Protocol

DIMENSIONS = 1024


class Embedder(Protocol):
    model: str

    async def embed(self, texts: list[str]) -> list[list[float]]: ...


class EmbeddingError(Exception):
    """The provider failed (model missing, out of memory, ...)."""


class CachingEmbedder:
    """Ch.22.1 "cached by content hash": an in-process LRU in front of any provider, keyed by model and text."""

    def __init__(self, inner: Embedder, max_entries: int = 20_000):
        self.inner, self.max_entries = inner, max_entries
        self.model = inner.model
        self._cache: OrderedDict[str, list[float]] = OrderedDict()

    @property
    def ready(self) -> bool:
        return bool(getattr(self.inner, "ready", True))

    async def embed(self, texts: list[str]) -> list[list[float]]:
        keys = [hashlib.sha256(f"{self.model}\0{t}".encode()).hexdigest() for t in texts]
        missing = [i for i, k in enumerate(keys) if k not in self._cache]
        if missing:
            vectors = await self.inner.embed([texts[i] for i in missing])
            for i, v in zip(missing, vectors, strict=True):
                self._cache[keys[i]] = v
        out = []
        for k in keys:
            self._cache.move_to_end(k)
            out.append(self._cache[k])
        while len(self._cache) > self.max_entries:
            self._cache.popitem(last=False)
        return out
