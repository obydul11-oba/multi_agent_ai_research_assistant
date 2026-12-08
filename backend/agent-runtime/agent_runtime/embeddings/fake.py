"""Deterministic, keyless embeddings for development and tests (``EMBEDDING_PROVIDER=fake``).

Feature hashing of lower-cased word unigrams and bigrams into 1024 signed buckets, L2-normalised: texts that share
words get a higher cosine similarity, so hybrid search behaves sensibly without a model. Not a semantic model.
"""
import hashlib
import math
import re

from agent_runtime.embeddings.base import DIMENSIONS

MODEL = "fake-hash-1024-v1"
_WORD = re.compile(r"[a-z0-9]+")


def vector(text: str) -> list[float]:
    words = _WORD.findall(text.lower())
    features = words + [f"{a} {b}" for a, b in zip(words, words[1:])]
    v = [0.0] * DIMENSIONS
    for f in features:
        h = hashlib.blake2b(f.encode(), digest_size=8).digest()
        idx = int.from_bytes(h[:4], "big") % DIMENSIONS
        v[idx] += 1.0 if h[4] & 1 else -1.0
    norm = math.sqrt(sum(x * x for x in v))
    if norm == 0:
        v[0] = 1.0   # empty text: a fixed unit vector, so the vector is always valid
        return v
    return [x / norm for x in v]


class FakeEmbedder:
    model = MODEL

    async def embed(self, texts: list[str]) -> list[list[float]]:
        return [vector(t) for t in texts]
