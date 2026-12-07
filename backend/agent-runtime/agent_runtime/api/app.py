"""Runtime API (FastAPI): health, manifest listing; intent analysis (U08) and embeddings (U10) are added later.

Internal only (Ch.7.2, Ch.19.4): the public proxy never routes here, and every non-health route needs a Core service
token. Run with: ``uv run uvicorn agent_runtime.api.app:app --port 8000``.
"""
from fastapi import FastAPI
from fastapi.responses import JSONResponse

from agent_runtime.api.auth import ServiceCaller
from agent_runtime.orchestrator.bootstrap import build_agent_registry
from agent_runtime.registry.agent_registry import AgentRegistry
from agent_runtime.settings import Settings, get_settings


def create_app(settings: Settings | None = None, registry: AgentRegistry | None = None) -> FastAPI:
    app = FastAPI(title="agent-runtime", docs_url=None, redoc_url=None, openapi_url=None)
    app.state.settings = settings or get_settings()
    app.state.registry = registry if registry is not None else build_agent_registry()

    @app.exception_handler(Exception)
    async def unexpected(request, exc):  # never leak internals (mirrors the Core's problem format)
        return JSONResponse(status_code=500, content={"type": "urn:rw:error:INTERNAL", "status": 500,
                                                      "code": "INTERNAL", "detail": "An unexpected error occurred"})

    @app.get("/internal/v1/health/live")
    async def live() -> dict:
        return {"status": "UP"}

    @app.get("/internal/v1/health/ready")
    async def ready() -> JSONResponse:
        agents = len(app.state.registry.manifests())
        body = {"status": "UP" if agents else "DOWN", "agents": agents,
                "llmProvider": app.state.settings.llm_provider}
        return JSONResponse(status_code=200 if agents else 503, content=body)

    @app.get("/internal/v1/manifests")
    async def manifests(caller: ServiceCaller) -> dict:
        """Agent versions deployed in this runtime, with hashes and schemas (Ch.7.2, Ch.9.4)."""
        return {"items": app.state.registry.manifests()}

    return app


app = create_app()
