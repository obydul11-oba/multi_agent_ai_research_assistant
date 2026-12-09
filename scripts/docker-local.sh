#!/usr/bin/env bash
# The whole app on this computer, every part in Docker: the only tools needed are Git, Docker and a bash shell.
#
#   scripts/docker-local.sh up      build (first time: several minutes), start, publish the agent catalog
#   scripts/docker-local.sh status  show the containers
#   scripts/docker-local.sh down    stop (your data is kept)
#   scripts/docker-local.sh wipe    stop and delete all data
#
# Uses infra/compose.prod.yaml with Mailpit (--profile local). Settings: .env.production (created from
# .env.production.example on the first run); secrets: .secrets/prod/ (created by scripts/prod-secrets.sh).
set -euo pipefail
cd "$(dirname "$0")/.."

ENV_FILE=.env.production
say() { printf '\033[1m==> %s\033[0m\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }
val() { sed -n "s/^$1=//p" "$ENV_FILE" | head -1; }
dc() { docker compose --env-file "$ENV_FILE" -f infra/compose.prod.yaml --profile local "$@"; }

prepare() {
  command -v docker >/dev/null || die "Docker is not installed (https://docs.docker.com/get-docker/)"
  docker info >/dev/null 2>&1 || die "Docker is not running: start Docker Desktop (or the Docker service) and try again"
  command -v openssl >/dev/null || die "openssl is missing (it comes with Git Bash, macOS and Linux)"
  if [ ! -f "$ENV_FILE" ]; then
    cp .env.production.example "$ENV_FILE"
    say "Created $ENV_FILE (settings)"
  fi
  scripts/prod-secrets.sh >/dev/null
}

publish_catalog() {
  say "Publishing the agent catalog"
  local out
  out="$(dc exec -T runtime-api python -m agent_runtime.catalog.publish --api http://api:8080 \
        --key /dev/stdin --activate < .secrets/ci-publisher.key.pem 2>&1)" || { echo "$out" | tail -5; die "publishing the agent catalog failed"; }
}

case "${1:-up}" in
  up)
    prepare
    say "Building and starting (the first time takes several minutes)"
    dc up -d --build --wait
    publish_catalog
    port="$(val PROXY_HTTP_PORT)"
    cat <<EOF

The app is running.
  Open the app : http://localhost:${port:-8088}
  Emails       : http://localhost:8025   (Mailpit: the account confirmation link arrives here)
Stop it with: scripts/docker-local.sh down
EOF
    ;;
  status) dc ps ;;
  down)   dc down ;;
  wipe)   dc down -v ;;
  *)      die "usage: $0 up | status | down | wipe" ;;
esac
