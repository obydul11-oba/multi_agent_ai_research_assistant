#!/usr/bin/env bash
# Run the Python runtime API locally (health, manifests; more endpoints in later units).
# Checkpoints use the rw_runtime role created by Flyway V3: start the Core API once first so the migration has run.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/env.sh
[ -f .env ] || cp .env.example .env
set -a; source .env; set +a
[ -f .secrets/core-api.pub.pem ] || scripts/gen-dev-keys.sh
export CORE_API_PUBLIC_KEY="$(cat .secrets/core-api.pub.pem)"
export RUNTIME_DATABASE_URL="${RUNTIME_DATABASE_URL:-postgresql://${RUNTIME_DB_USER:-rw_runtime}:${RUNTIME_DB_PASSWORD:-rw-runtime-dev-only}@localhost:${POSTGRES_PORT:-5432}/${POSTGRES_DB}}"
cd backend/agent-runtime
exec uv run uvicorn agent_runtime.api.app:app --host 127.0.0.1 --port "${RUNTIME_PORT:-8000}"
