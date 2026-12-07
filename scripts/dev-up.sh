#!/usr/bin/env bash
# Start local infrastructure (PostgreSQL+pgvector, Redis, SeaweedFS) and wait until healthy.
set -euo pipefail
cd "$(dirname "$0")/.."
[ -f .env ] || { cp .env.example .env; echo "Created .env from .env.example"; }
docker compose --env-file .env -f infra/compose.yaml up -d --wait
docker compose --env-file .env -f infra/compose.yaml ps
