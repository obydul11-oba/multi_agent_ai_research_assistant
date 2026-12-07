#!/usr/bin/env bash
# Verify the developer toolchain. Exit code = number of missing required tools.
cd "$(dirname "$0")/.."
# shellcheck source=/dev/null
source scripts/env.sh
missing=0
check() { # name, command, min-hint
  if command -v "$1" >/dev/null 2>&1; then
    printf "  OK       %-8s %s\n" "$1" "$($2 2>&1 | head -1)"
  else
    printf "  MISSING  %-8s (need %s)\n" "$1" "$3"; missing=$((missing + 1))
  fi
}
echo "Toolchain:"
check java   "java -version"            "JDK 25"
check mvn    "mvn -v"                   "Maven 3.9+"
check node   "node --version"           "Node.js LTS"
check npm    "npm --version"            "npm"
check uv     "uv --version"             "uv"
check git    "git --version"            "git"
check docker "docker --version"         "Docker Engine"
if command -v docker >/dev/null 2>&1; then
  if docker compose version >/dev/null 2>&1; then
    echo "  OK       compose  $(docker compose version | head -1)"
  else
    echo "  MISSING  compose  (docker compose plugin)"; missing=$((missing + 1))
  fi
  docker info >/dev/null 2>&1 || { echo "  ERROR    docker daemon not reachable (is your user in the 'docker' group? log out/in)"; missing=$((missing + 1)); }
fi
exit $missing
