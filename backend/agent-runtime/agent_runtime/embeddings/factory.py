"""Builds the configured embedder (``EMBEDDING_PROVIDER``: ``fake`` or ``bge-m3``), with the content-hash cache."""
from agent_runtime.embeddings.base import CachingEmbedder, Embedder
from agent_runtime.embeddings.fake import FakeEmbedder


def create_embedder(settings) -> Embedder:
    if settings.embedding_provider == "bge-m3":
        from agent_runtime.embeddings.bge import BgeM3Embedder
        inner = BgeM3Embedder(settings.embedding_model, settings.embedding_device)
    else:
        inner = FakeEmbedder()
    return CachingEmbedder(inner)
