# Python runtime: one image for the runtime API, the agent worker and the ingestion worker (Ch.30.3).
#   docker build -f infra/docker/runtime.Dockerfile -t rw-runtime .
#   docker build -f infra/docker/runtime.Dockerfile --build-arg EXTRAS="--extra docling --extra bge" -t rw-runtime:full .
# The repository layout is kept (/app/backend/agent-runtime, /app/contracts): manifests and intent rules are read
# from contracts/.
FROM ghcr.io/astral-sh/uv:0.13 AS uv

FROM python:3.12-slim
COPY --from=uv /uv /usr/local/bin/uv
ARG EXTRAS=""
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PROJECT_ENVIRONMENT=/app/.venv PATH=/app/.venv/bin:$PATH \
    PYTHONUNBUFFERED=1 LOG_FORMAT=json
RUN groupadd --system app && useradd --system --gid app --create-home --home /home/app app \
 && apt-get update && apt-get install -y --no-install-recommends util-linux && rm -rf /var/lib/apt/lists/*
WORKDIR /app/backend/agent-runtime
COPY backend/agent-runtime/pyproject.toml backend/agent-runtime/uv.lock ./
RUN uv sync --frozen --no-dev --no-install-project $EXTRAS
COPY contracts /app/contracts
COPY backend/agent-runtime ./
RUN uv sync --frozen --no-dev $EXTRAS
COPY infra/docker/secrets-entrypoint.sh /usr/local/bin/secrets-entrypoint
COPY infra/docker/runtime-start.sh /usr/local/bin/runtime-start
USER app
EXPOSE 8000
ENTRYPOINT ["secrets-entrypoint"]
# Default: the process named by RW_PROCESS (api on PORT, default 8000; agent-worker; ingestion-worker).
# Compose may still pass the command directly (python -m agent_runtime.orchestrator.worker | ...ingestion.worker).
CMD ["runtime-start"]
