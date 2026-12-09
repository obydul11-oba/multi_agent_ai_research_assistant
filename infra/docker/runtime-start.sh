#!/bin/sh
# Default command of the runtime image: one image, three processes (Ch.30.3), chosen by RW_PROCESS so platforms that
# configure services with environment variables (Render, D103) need no command override. Compose passes the command.
#   RW_PROCESS=api (default) | agent-worker | ingestion-worker ; the API listens on PORT (default 8000).
set -eu
case "${RW_PROCESS:-api}" in
  api) exec uvicorn agent_runtime.api.app:app --host 0.0.0.0 --port "${PORT:-8000}" --no-access-log ;;
  agent-worker) exec python -m agent_runtime.orchestrator.worker ;;
  ingestion-worker) exec python -m agent_runtime.ingestion.worker ;;
  *) echo "unknown RW_PROCESS: $RW_PROCESS (api, agent-worker, ingestion-worker)" >&2; exit 64 ;;
esac
