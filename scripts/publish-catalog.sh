#!/usr/bin/env bash
# Validates and publishes the tool catalog and all agent manifests to a running Core API, as CI does (Ch.9.4).
# Usage: scripts/publish-catalog.sh [--activate] [--check-only]     (API defaults to http://localhost:8080)
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/env.sh
[ -f .secrets/ci-publisher.key.pem ] || scripts/gen-dev-keys.sh
cd backend/agent-runtime
exec uv run python -m agent_runtime.catalog.publish --api "${API_URL:-http://localhost:8080}" \
  --key ../../.secrets/ci-publisher.key.pem "$@"
