"""Runtime API (FastAPI): health, manifest listing, intent analysis (U08); embeddings (U10).

Internal only (Ch.7.2, Ch.19.4): the public proxy never routes here, and every non-health route needs a Core service
token. Run with: ``uv run uvicorn agent_runtime.api.app:app --port 8000``.
"""
import asyncio
import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse

from agent_runtime.api.auth import ServiceCaller
from agent_runtime.embeddings.base import DIMENSIONS, Embedder
from agent_runtime.embeddings.factory import create_embedder
from agent_runtime.intent.analyzer import IntentAnalyzer, IntentError
from agent_runtime.llm.factory import build_llm_gateway
from agent_runtime.observability import bound, trace_id_of
from agent_runtime.orchestrator.bootstrap import build_agent_registry
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.schemas.embeddings import EmbeddingRequest
from agent_runtime.schemas.intent import IntentRequest
from agent_runtime.settings import Settings, get_settings

log = logging.getLogger("agent_runtime.api")


def create_app(settings: Settings | None = None, registry: AgentRegistry | None = None,
               analyzer: IntentAnalyzer | None = None, embedder: Embedder | None = None) -> FastAPI:
    @asynccontextmanager
    async def lifespan(app: FastAPI):
        # Ch.26.3: readiness waits for the embedding model; load it in the background, not on the first request.
        warm = asyncio.create_task(_warm_up(app.state.embedder))
        yield
        warm.cancel()

    app = FastAPI(title="agent-runtime", docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
    app.state.settings = settings or get_settings()
    app.state.registry = registry if registry is not None else build_agent_registry()
    app.state.analyzer = analyzer or IntentAnalyzer(build_llm_gateway(app.state.settings))
    app.state.embedder = embedder or create_embedder(app.state.settings)

    @app.middleware("http")
    async def trace(request: Request, call_next):
        """Continues the Core's W3C trace in this request's log lines (Ch.19.8)."""
        with bound(traceId=trace_id_of(request.headers.get("traceparent"))):
            return await call_next(request)

    @app.exception_handler(Exception)
    async def unexpected(request, exc):  # never leak internals (mirrors the Core's problem format)
        return JSONResponse(status_code=500, content={"type": "urn:rw:error:INTERNAL", "status": 500,
                                                      "code": "INTERNAL", "detail": "An unexpected error occurred"})

    @app.get("/internal/v1/health/live")
    async def live() -> dict:
        return {"status": "UP"}

    @app.get("/internal/v1/health/ready")
    async def ready() -> JSONResponse:
        """Ch.26.3: manifests loaded and embedding model ready. Never checks external providers."""
        agents = len(app.state.registry.manifests())
        embedding = bool(getattr(app.state.embedder, "ready", True))
        up = agents > 0 and embedding
        body = {"status": "UP" if up else "DOWN", "agents": agents, "embeddingReady": embedding,
                "llmProvider": app.state.settings.llm_provider}
        return JSONResponse(status_code=200 if up else 503, content=body)

    @app.get("/internal/v1/manifests")
    async def manifests(caller: ServiceCaller) -> dict:
        """Agent versions deployed in this runtime, with hashes and schemas (Ch.7.2, Ch.9.4)."""
        return {"items": app.state.registry.manifests()}

    @app.post("/internal/v1/intent/analyze")
    async def analyze(req: IntentRequest, caller: ServiceCaller) -> JSONResponse:
        """Structured intent and ordinal relevance (Ch.8.1). Answers inside the Core's 8 s read timeout or fails,
        and the Core then uses its rules fallback."""
        try:
            async with asyncio.timeout(app.state.settings.intent_timeout_s):
                result = await app.state.analyzer.analyze(req)
        except (TimeoutError, IntentError) as e:
            log.warning("intent analysis failed: %s", type(e).__name__)
            return JSONResponse(status_code=503, content={
                "type": "urn:rw:error:INTENT_UNAVAILABLE", "status": 503, "code": "INTENT_UNAVAILABLE",
                "detail": "intent analysis did not complete; use the rules fallback"})
        return JSONResponse(content=result.model_dump(mode="json", by_alias=True))

    @app.post("/internal/v1/embeddings")
    async def embeddings(req: EmbeddingRequest, caller: ServiceCaller) -> JSONResponse:
        """Vectors for up to 64 texts with the configured model (Ch.19.4); 1024 dimensions, L2-normalised."""
        embedder = app.state.embedder
        try:
            vectors = await embedder.embed(req.texts)
        except Exception as e:
            log.warning("embedding failed: %s", type(e).__name__)
            return JSONResponse(status_code=503, content={
                "type": "urn:rw:error:EMBEDDING_UNAVAILABLE", "status": 503, "code": "EMBEDDING_UNAVAILABLE",
                "detail": "the embedding model is not available"})
        return JSONResponse(content={"model": embedder.model, "dimensions": DIMENSIONS, "vectors": vectors})

    return app


async def _warm_up(embedder: Embedder) -> None:
    try:
        await embedder.embed(["readiness warm-up"])
    except Exception as e:
        log.warning("embedding warm-up failed: %s", type(e).__name__)


app = create_app()
