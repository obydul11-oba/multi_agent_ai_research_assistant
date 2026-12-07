#!/usr/bin/env bash
# Stop local infrastructure. Pass --wipe to also delete volumes (all local data).
set -euo pipefail
cd "$(dirname "$0")/.."
if [ "${1:-}" = "--wipe" ]; then
  docker compose --env-file .env -f infra/compose.yaml down -v
else
  docker compose --env-file .env -f infra/compose.yaml down
fi
