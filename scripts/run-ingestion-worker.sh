#!/usr/bin/env bash
# Run an ingestion worker locally (Ch.15.3, Ch.22): reads INGEST commands from Redis, parses, chunks and embeds
# uploaded PDFs, and reports to the Core API. Needs the Core API running (scripts/run-api.sh).
# Docling is used when installed (`uv sync --extra docling`) and its models are fetched (scripts/fetch-models.sh);
# otherwise the pypdf fallback runs and documents end PARTIAL only when pages have no text.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/env.sh
[ -f .env ] || cp .env.example .env
set -a; source .env; set +a
[ -f .secrets/agent-runtime.key.pem ] || scripts/gen-dev-keys.sh
export AGENT_RUNTIME_PRIVATE_KEY="$(cat .secrets/agent-runtime.key.pem)"
export CORE_API_URL="${CORE_API_URL:-http://localhost:${API_PORT:-8080}}"
export REDIS_URL="${REDIS_URL:-redis://${REDIS_HOST:-localhost}:${REDIS_PORT:-6379}/0}"
cd backend/agent-runtime
if [ -z "${DOCLING_ARTIFACTS_PATH:-}" ] && [ -d models/docling ]; then
  export DOCLING_ARTIFACTS_PATH="$PWD/models/docling"
fi
exec uv run python -m agent_runtime.ingestion.worker
