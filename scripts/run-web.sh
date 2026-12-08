#!/usr/bin/env bash
# Run the web app (Next.js, http://localhost:3000). It proxies /api/* to the Core API (API_ORIGIN, default
# http://localhost:8080), so start scripts/run-api.sh first. Installs dependencies on first run.
set -euo pipefail
cd "$(dirname "$0")/../frontend"
[ -d node_modules ] || npm ci
export NEXT_TELEMETRY_DISABLED=1
exec npx next dev --port "${WEB_PORT:-3000}"
