#!/usr/bin/env bash
# Run the Core API locally against the Compose services (start them first with scripts/dev-up.sh).
# Flyway migrates the database on start-up.
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/env.sh
[ -f .env ] || cp .env.example .env
set -a; source .env; set +a
export DB_URL="jdbc:postgresql://localhost:${POSTGRES_PORT:-5432}/${POSTGRES_DB}"
cd backend/api
exec mvn -q -B spring-boot:run "$@"
