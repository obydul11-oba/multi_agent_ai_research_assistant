#!/usr/bin/env bash
# Run an agent worker locally (Ch.11.10): reads RUN commands from Redis, runs agents, reports to the Core API.
# Needs the Core API running (scripts/run-api.sh), which also creates the rw_runtime database role on first start.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/env.sh
[ -f .env ] || cp .env.example .env
set -a; source .env; set +a
[ -f .secrets/agent-runtime.key.pem ] || scripts/gen-dev-keys.sh
export AGENT_RUNTIME_PRIVATE_KEY="$(cat .secrets/agent-runtime.key.pem)"
export RUNTIME_DATABASE_URL="${RUNTIME_DATABASE_URL:-postgresql://${RUNTIME_DB_USER:-rw_runtime}:${RUNTIME_DB_PASSWORD:-rw-runtime-dev-only}@localhost:${POSTGRES_PORT:-5432}/${POSTGRES_DB}}"
export CORE_API_URL="${CORE_API_URL:-http://localhost:${API_PORT:-8080}}"
export REDIS_URL="${REDIS_URL:-redis://${REDIS_HOST:-localhost}:${REDIS_PORT:-6379}/0}"
cd backend/agent-runtime
exec uv run python -m agent_runtime.orchestrator.worker
