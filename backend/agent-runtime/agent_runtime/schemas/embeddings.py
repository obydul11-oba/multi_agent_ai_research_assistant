"""Runtime embeddings endpoint contract (Ch.19.4 ``POST /internal/v1/embeddings``)."""
from pydantic import BaseModel, ConfigDict, Field, field_validator

MAX_TEXTS = 64
MAX_TEXT_CHARS = 20_000


class EmbeddingRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    texts: list[str] = Field(min_length=1, max_length=MAX_TEXTS)

    @field_validator("texts")
    @classmethod
    def _bounded(cls, texts: list[str]) -> list[str]:
        if any(not t.strip() or len(t) > MAX_TEXT_CHARS for t in texts):
            raise ValueError(f"each text must be non-blank and at most {MAX_TEXT_CHARS} characters")
        return texts
