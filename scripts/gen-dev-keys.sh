#!/usr/bin/env bash
# Creates local ES256 key pairs for service-to-service JWTs (blueprint Ch.19.6) in .secrets/ (git-ignored).
# Existing keys are kept. Production keys come from a secret manager, never from this script.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .secrets && chmod 700 .secrets
for name in ci-publisher agent-runtime core-api; do
  key=".secrets/$name.key.pem"; pub=".secrets/$name.pub.pem"
  if [ -f "$key" ]; then echo "kept    $key"; continue; fi
  openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 2>/dev/null | openssl pkcs8 -topk8 -nocrypt -out "$key"
  openssl pkey -in "$key" -pubout -out "$pub"
  chmod 600 "$key"
  echo "created $key and $pub"
done
