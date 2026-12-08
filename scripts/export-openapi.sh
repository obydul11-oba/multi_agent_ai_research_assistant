#!/usr/bin/env bash
# Regenerate the public API contract (contracts/openapi/public.yaml) from the Core API, then the web client's types
# (frontend/src/lib/api-client/schema.ts). Run after changing a public route or DTO; OpenApiContractTest and
# `npm run api:check` fail until both are current.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/env.sh
(cd backend/api && UPDATE_CONTRACTS=true mvn -q -B test -Dtest=OpenApiContractTest -Dsurefire.failIfNoSpecifiedTests=false)
(cd frontend && npm run -s api:generate)
git --no-pager diff --stat -- contracts/openapi/public.yaml frontend/src/lib/api-client/schema.ts || true
