#!/usr/bin/env bash
# Creates the secret files infra/compose.prod.yaml reads, for a LOCAL production-like run only: random passwords
# and a copy of the development ES256 keys. Real deployments create these in their secret manager (docs/KEYS.md).
#   scripts/prod-secrets.sh [dir]        default: .secrets/prod (gitignored)
set -euo pipefail
cd "$(dirname "$0")/.."
dir="${1:-.secrets/prod}"
mkdir -p "$dir"
chmod 700 "$dir"
[ -f .secrets/core-api.key.pem ] || scripts/gen-dev-keys.sh
rand() { head -c 24 /dev/urandom | base64 | tr -d '/+=' ; }
for f in postgres_password runtime_db_password s3_secret_key proxy_shared_secret; do
  [ -s "$dir/$f" ] || rand > "$dir/$f"
done
[ -f "$dir/smtp_password" ] || : > "$dir/smtp_password"
[ -f "$dir/anthropic_api_key" ] || : > "$dir/anthropic_api_key"
db="${POSTGRES_DB:-research_workspace}"
printf 'postgresql://rw_runtime:%s@postgres:5432/%s' "$(cat "$dir/runtime_db_password")" "$db" > "$dir/runtime_database_url"
for k in core-api.key.pem core-api.pub.pem agent-runtime.key.pem agent-runtime.pub.pem ci-publisher.pub.pem; do
  cp ".secrets/$k" "$dir/$k"
done
chmod 644 "$dir"/*   # read by the non-root users of the containers; the directory itself stays private
echo "secrets in $dir"
