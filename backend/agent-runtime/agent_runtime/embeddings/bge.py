"""BGE-M3 dense embeddings, self-hosted (Ch.23.2 starting candidate: 1024 dimensions, multilingual, MIT licence).

Needs the ``bge`` extra (``uv sync --extra bge``) and downloads the model (about 2.3 GB) on first use. Encoding runs
in a thread so the event loop stays responsive.
"""
import asyncio
import threading

from agent_runtime.embeddings.base import DIMENSIONS, EmbeddingError


class BgeM3Embedder:
    def __init__(self, model: str = "BAAI/bge-m3", device: str | None = None, batch_size: int = 16):
        self.model = model
        self._device, self._batch = device, batch_size
        self._st = None
        self._lock = threading.Lock()

    def _load(self):
        with self._lock:
            if self._st is None:
                try:
                    from sentence_transformers import SentenceTransformer
                except ImportError as e:
                    raise EmbeddingError("EMBEDDING_PROVIDER=bge-m3 needs `uv sync --extra bge`") from e
                self._st = SentenceTransformer(self.model, device=self._device)
                dims = self._st.get_sentence_embedding_dimension()
                if dims != DIMENSIONS:
                    raise EmbeddingError(f"{self.model} has {dims} dimensions; the schema needs {DIMENSIONS}")
        return self._st

    @property
    def ready(self) -> bool:
        """Ch.26.3 runtime readiness: the model is loaded."""
        return self._st is not None

    def _encode(self, texts: list[str]) -> list[list[float]]:
        st = self._load()
        out = st.encode(texts, batch_size=self._batch, normalize_embeddings=True, convert_to_numpy=True)
        return [[float(x) for x in row] for row in out]

    async def embed(self, texts: list[str]) -> list[list[float]]:
        if not texts:
            return []
        try:
            return await asyncio.to_thread(self._encode, texts)
        except EmbeddingError:
            raise
        except Exception as e:   # model download, memory, ...
            raise EmbeddingError(f"{type(e).__name__}: {e}") from e
