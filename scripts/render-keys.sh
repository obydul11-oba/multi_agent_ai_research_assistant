#!/usr/bin/env bash
# Creates a NEW set of ES256 service keys for the Render deployment (never the development keys) in .secrets/render/
# (git-ignored) and says which file goes into which Render variable (docs/runbooks/deploy-render.md).
#   scripts/render-keys.sh            existing keys in .secrets/render/ are kept
set -euo pipefail
cd "$(dirname "$0")/.."
dir=.secrets/render
mkdir -p "$dir" && chmod 700 "$dir"
for name in core-api agent-runtime ci-publisher; do
  key="$dir/$name.key.pem"; pub="$dir/$name.pub.pem"
  if [ -f "$key" ]; then echo "kept    $key"; continue; fi
  openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 2>/dev/null | openssl pkcs8 -topk8 -nocrypt -out "$key"
  openssl pkey -in "$key" -pubout -out "$pub"
  chmod 600 "$key"
  echo "created $key and $pub"
done
cat <<TXT

Paste each file's whole content (including the BEGIN/END lines) into the Render variable:
  rw-api               RW_CORE_API_PRIVATE_KEY      <- $dir/core-api.key.pem
                       RW_CORE_API_PUBLIC_KEY       <- $dir/core-api.pub.pem
                       RW_AGENT_RUNTIME_PUBLIC_KEY  <- $dir/agent-runtime.pub.pem
                       RW_CI_PUBLISHER_PUBLIC_KEY   <- $dir/ci-publisher.pub.pem
  rw-runtime, rw-agent-worker, rw-ingestion-worker
                       AGENT_RUNTIME_PRIVATE_KEY    <- $dir/agent-runtime.key.pem
                       CORE_API_PUBLIC_KEY          <- $dir/core-api.pub.pem
Keep $dir/ci-publisher.key.pem on your machine (or in CI): it publishes the agent catalog.
TXT
