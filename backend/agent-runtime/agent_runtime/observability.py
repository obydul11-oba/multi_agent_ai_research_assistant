"""Logging context and JSON logs (blueprint Ch.19.8, Ch.26.1).

One W3C trace context starts at the browser request, travels in the command's ``traceparent`` field and is continued
here; every log line carries ``traceId`` and, inside a run, ``executionId``, ``attemptNo`` and ``projectId`` (or
``ingestionJobId``). Values live in context variables, so concurrent runs in one worker never mix. Log messages
never include document text or prompts by default (Ch.26.1): call sites log ids, counts and error classes.
"""
import contextvars
import json
import logging
import re
import secrets
import time
from collections.abc import Iterator
from contextlib import contextmanager

_FIELDS = ("traceId", "executionId", "attemptNo", "projectId", "ingestionJobId")
_context: contextvars.ContextVar[dict[str, str]] = contextvars.ContextVar("rw_log_context", default={})
_W3C = re.compile(r"^00-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}$")


def trace_id_of(traceparent: str | None) -> str | None:
    m = _W3C.match((traceparent or "").strip())
    return m.group(1) if m and m.group(1) != "0" * 32 else None


def bind(**values) -> None:
    """Adds values to the current context (this task and the tasks it starts afterwards)."""
    current = dict(_context.get())
    current.update({k: str(v) for k, v in values.items() if v is not None})
    _context.set(current)


@contextmanager
def bound(**values) -> Iterator[None]:
    token = _context.set({**_context.get(), **{k: str(v) for k, v in values.items() if v is not None}})
    try:
        yield
    finally:
        _context.reset(token)


def continue_trace(traceparent: str | None) -> str:
    """Binds the trace of ``traceparent`` (or a new one) and returns its trace id."""
    trace_id = trace_id_of(traceparent) or secrets.token_hex(16)
    bind(traceId=trace_id)
    return trace_id


def outgoing_traceparent() -> str | None:
    """A ``traceparent`` header for a call made in the current context (new span id), or None outside a trace."""
    trace_id = _context.get().get("traceId")
    return f"00-{trace_id}-{secrets.token_hex(8)}-01" if trace_id else None


def current() -> dict[str, str]:
    return dict(_context.get())


class ContextFilter(logging.Filter):
    """Copies the context onto each record (``record.rw``) for both formatters."""

    def filter(self, record: logging.LogRecord) -> bool:
        record.rw = _context.get()
        return True


class JsonFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        body = {"@timestamp": time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(record.created))
                + f".{int(record.msecs):03d}Z",
                "level": record.levelname, "logger": record.name, "message": record.getMessage()}
        body.update(getattr(record, "rw", {}) or {})
        if record.exc_info:
            body["error.type"] = record.exc_info[0].__name__ if record.exc_info[0] else None
            body["error.stack_trace"] = self.formatException(record.exc_info)
        return json.dumps(body, ensure_ascii=False)


class TextFormatter(logging.Formatter):
    def __init__(self):
        super().__init__("%(asctime)s %(levelname)s %(name)s %(message)s")

    def format(self, record: logging.LogRecord) -> str:
        line = super().format(record)
        ctx = getattr(record, "rw", {}) or {}
        tags = " ".join(f"{k}={ctx[k]}" for k in _FIELDS if k in ctx)
        return f"{line} [{tags}]" if tags else line


def configure_logging(fmt: str = "text", level: int = logging.INFO) -> None:
    """Root logger for a runtime process: JSON lines or text, both with the run context."""
    handler = logging.StreamHandler()
    handler.addFilter(ContextFilter())
    handler.setFormatter(JsonFormatter() if fmt == "json" else TextFormatter())
    root = logging.getLogger()
    root.handlers[:] = [handler]
    root.setLevel(level)
