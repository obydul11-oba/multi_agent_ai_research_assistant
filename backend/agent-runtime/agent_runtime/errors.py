"""Typed error taxonomy (blueprint Ch.11.9, Ch.27.8)."""
from enum import StrEnum


class ErrorClass(StrEnum):
    TRANSIENT = "TRANSIENT"  # provider 429/5xx, network: retry with backoff
    OUTPUT = "OUTPUT"        # schema/evidence failure after repair: one retry
    INPUT = "INPUT"          # bad or missing input: never retry
    POLICY = "POLICY"        # permission or budget violation: never retry
    INTERNAL = "INTERNAL"    # bug: no automatic retry, alert


class AgentError(Exception):
    def __init__(self, error_class: ErrorClass, code: str, message: str):
        super().__init__(message)
        self.error_class = error_class
        self.code = code

    @property
    def retryable(self) -> bool:
        return self.error_class in (ErrorClass.TRANSIENT, ErrorClass.OUTPUT)
