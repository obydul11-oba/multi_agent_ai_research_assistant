#!/usr/bin/env bash
# Backend on this laptop, public through a Cloudflare quick tunnel, for the web app on Vercel (D104,
# docs/runbooks/deploy-laptop-tunnel.md).
#
#   scripts/laptop-backend.sh up [--new-url]   start (or update) everything; prints the public address
#   scripts/laptop-backend.sh status           containers and the current address
#   scripts/laptop-backend.sh down             stop everything (data is kept)
#
# `up` starts the tunnel first (its address is random), gives the address to the API, waits for it, publishes the
# agent catalog and, when .secrets/laptop/vercel_token is there, sets the Vercel variables and redeploys the web app
# if the address changed. A running tunnel keeps its address; --new-url asks for a new one.
set -euo pipefail
cd "$(dirname "$0")/.."

ENV_FILE=.env.laptop
STATE=.secrets/laptop
PROJECT=rwlaptop
PROXY_PORT=8090

say() { printf '\033[1m==> %s\033[0m\n' "$*" >&2; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }
# A value of .env.laptop (first match, quotes removed); empty when unset.
val() { sed -n "s/^$1=//p" "$ENV_FILE" | head -1 | sed 's/^"\(.*\)"$/\1/'; }

dc() {
  TUNNEL_URL="$(cat "$STATE/tunnel_url" 2>/dev/null || true)" \
    docker compose -p "$PROJECT" --env-file "$ENV_FILE" -f infra/compose.prod.yaml -f infra/compose.laptop.yaml "$@"
}

tunnel_url_in_logs() {
  dc logs --no-log-prefix tunnel 2>/dev/null | grep -oE 'https://[a-z0-9-]+\.trycloudflare\.com' | tail -1 || true
}

http_code() { curl -s -o /dev/null -w '%{http_code}' -m 10 "$1" || true; }

check_setup() {
  command -v docker >/dev/null || die "Docker is not installed"
  if [ ! -f "$ENV_FILE" ]; then
    cp .env.laptop.example "$ENV_FILE"
    die "created $ENV_FILE: set WEB_BASE_URL to your Vercel address, then run this again"
  fi
  case "$(val WEB_BASE_URL)" in
    https://your-project.vercel.app|"") die "set WEB_BASE_URL in $ENV_FILE to your Vercel address" ;;
  esac
  local missing=0
  for f in postgres_password runtime_db_password runtime_database_url s3_secret_key smtp_password anthropic_api_key \
           core-api.key.pem core-api.pub.pem agent-runtime.key.pem agent-runtime.pub.pem ci-publisher.pub.pem \
           proxy_shared_secret; do
    [ -f ".secrets/prod/$f" ] || missing=1
  done
  if [ "$missing" = 1 ]; then
    say "Creating the missing secrets in .secrets/prod (scripts/prod-secrets.sh)"
    scripts/prod-secrets.sh
  fi
  [ -f .secrets/ci-publisher.key.pem ] || die ".secrets/ci-publisher.key.pem is missing (scripts/gen-dev-keys.sh)"
  mkdir -p "$STATE" && chmod 700 "$STATE"
}

start_tunnel() {
  local new_url="$1" url=""
  if [ "$new_url" = 0 ] && [ -n "$(dc ps -q --status running tunnel 2>/dev/null)" ]; then
    url="$(tunnel_url_in_logs)"
  fi
  if [ -z "$url" ]; then
    say "Starting the Cloudflare quick tunnel"
    dc up -d --no-deps --force-recreate tunnel >/dev/null
    for _ in $(seq 1 60); do
      url="$(tunnel_url_in_logs)"
      [ -n "$url" ] && break
      sleep 1
    done
    [ -n "$url" ] || { dc logs --tail 30 tunnel; die "the tunnel gave no address (see the log above)"; }
  fi
  printf '%s\n' "$url" > "$STATE/tunnel_url"
  echo "$url"
}

wait_for_api() {
  say "Waiting for the API (first start: a few minutes)"
  for _ in $(seq 1 120); do
    # 401 = up (the agent list needs a session).
    [ "$(http_code "http://127.0.0.1:$PROXY_PORT/api/v1/agents")" = 401 ] && return 0
    sleep 3
  done
  dc ps
  die "the API did not come up: dc logs api (docker compose -p $PROJECT ... logs api)"
}

publish_catalog() {
  say "Publishing the agent catalog"
  # On the private network: /internal is not reachable through the tunnel.
  if ! docker run --rm --user "$(id -u)" --network "${PROJECT}_internal" \
      -v "$PWD/.secrets/ci-publisher.key.pem:/run/ci.key:ro" \
      --entrypoint python "$(val IMAGE_PREFIX)-runtime:$(val IMAGE_TAG)" \
      -m agent_runtime.catalog.publish --api http://api:8080 --key /run/ci.key --activate >"$STATE/publish.log" 2>&1; then
    tail -5 "$STATE/publish.log"
    die "publishing the agent catalog failed (full log: $STATE/publish.log)"
  fi
}

wait_for_tunnel() {
  local url="$1" code=""
  say "Checking the public address"
  for _ in $(seq 1 30); do
    code="$(http_code "$url/api/v1/agents")"
    [ "$code" = 401 ] && return 0
    sleep 2
  done
  die "$url/api/v1/agents answered $code instead of 401: the tunnel is not passing requests on"
}

# Sets one production variable of the Vercel project (overwrites an existing one).
vercel_env() {
  local key="$1" value="$2" type="$3" team query body
  team="$(val VERCEL_TEAM_ID)"
  query="upsert=true${team:+&teamId=$team}"
  body="$(KEY="$key" VALUE="$value" TYPE="$type" python3 -c \
    'import json,os; print(json.dumps({"key":os.environ["KEY"],"value":os.environ["VALUE"],"type":os.environ["TYPE"],"target":["production"]}))')"
  local code
  code="$(curl -s -o "$STATE/vercel.log" -w '%{http_code}' -m 30 -X POST \
    -H @<(printf 'Authorization: Bearer %s\n' "$(cat "$STATE/vercel_token")") -H 'Content-Type: application/json' \
    --data-binary @<(printf '%s' "$body") \
    "https://api.vercel.com/v10/projects/$(val VERCEL_PROJECT)/env?$query")" || true
  case "$code" in 200|201) ;; *) cat "$STATE/vercel.log" >&2; echo >&2; die "Vercel refused $key (HTTP $code)" ;; esac
  python3 -c 'import json,sys; sys.exit(1 if json.load(open(sys.argv[1])).get("failed") else 0)' "$STATE/vercel.log" \
    || { cat "$STATE/vercel.log" >&2; echo >&2; die "Vercel refused $key"; }
}

update_vercel() {
  local url="$1"
  if [ "$(cat "$STATE/vercel_synced_url" 2>/dev/null || true)" = "$url" ]; then
    say "Vercel already points at $url"
    return 0
  fi
  if [ ! -s "$STATE/vercel_token" ] || [ -z "$(val VERCEL_PROJECT)" ]; then
    cat <<EOF

Vercel is not updated automatically (no $STATE/vercel_token or VERCEL_PROJECT). In Vercel → your project →
Settings → Environment Variables (Production), set:
  API_ORIGIN        $url
  S3_PUBLIC_ORIGIN  $url
  RW_PROXY_SECRET   the content of .secrets/prod/proxy_shared_secret   (only once; mark it Sensitive)
then Deployments → the latest one → ⋯ → Redeploy. Do this again whenever the address changes.
EOF
    return 0
  fi
  say "Setting the Vercel variables"
  vercel_env API_ORIGIN "$url" plain
  vercel_env S3_PUBLIC_ORIGIN "$url" plain
  vercel_env RW_PROXY_SECRET "$(cat .secrets/prod/proxy_shared_secret)" sensitive
  if [ -s "$STATE/vercel_deploy_hook" ]; then
    say "Redeploying the web app (Vercel deploy hook; takes about 1-2 minutes)"
    curl -fsS -m 30 -X POST "$(cat "$STATE/vercel_deploy_hook")" >/dev/null || die "the deploy hook failed"
    printf '%s\n' "$url" > "$STATE/vercel_synced_url"
  else
    echo "No $STATE/vercel_deploy_hook: redeploy in Vercel yourself (Deployments → latest → ⋯ → Redeploy)."
  fi
}

cmd="${1:-up}"
case "$cmd" in
  up)
    new_url=0
    [ "${2:-}" = "--new-url" ] && new_url=1
    check_setup
    url="$(start_tunnel "$new_url")"
    say "Starting the backend (images are built when the code changed)"
    dc up -d --build --remove-orphans
    wait_for_api
    publish_catalog
    wait_for_tunnel "$url"
    update_vercel "$url"
    cat <<EOF

Backend is up.
  Public address : $url   (API_ORIGIN and S3_PUBLIC_ORIGIN in Vercel)
  Web app        : $(val WEB_BASE_URL)
  Emails         : http://127.0.0.1:${LAPTOP_MAILPIT_PORT:-8026}   (Mailpit, unless real SMTP is set)
The site works while this laptop is on and online. After a restart of the laptop or of Docker, run this again:
the tunnel gets a new address and Vercel must be redeployed (automatic with a Vercel token and deploy hook).
EOF
    ;;
  status)
    dc ps
    echo "Public address: $(cat "$STATE/tunnel_url" 2>/dev/null || echo none)"
    ;;
  down)
    dc down
    rm -f "$STATE/tunnel_url"
    ;;
  *)
    die "usage: $0 up [--new-url] | status | down"
    ;;
esac
