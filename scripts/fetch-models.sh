#!/usr/bin/env bash
# Download the self-hosted models once (the parse sandbox runs offline, Ch.25.1). Models stay out of Git.
#   scripts/fetch-models.sh          Docling layout and table models -> backend/agent-runtime/models/docling (~0.9 GB)
#   scripts/fetch-models.sh --bge    also BAAI/bge-m3 into the Hugging Face cache (~2.3 GB), for EMBEDDING_PROVIDER=bge-m3
# Note: `uv sync` installs exactly the extras named, so run with --bge again if BGE-M3 is in use.
set -euo pipefail
cd "$(dirname "$0")/../backend/agent-runtime"
extras=(--extra docling)
[ "${1:-}" = "--bge" ] && extras+=(--extra bge)
uv sync "${extras[@]}"
uv run "${extras[@]}" docling-tools models download -o models/docling layout tableformer tableformerv2
echo "Docling models in $PWD/models/docling (scripts/run-ingestion-worker.sh sets DOCLING_ARTIFACTS_PATH)"
if [ "${1:-}" = "--bge" ]; then
  uv run "${extras[@]}" python -c "from huggingface_hub import snapshot_download; print(snapshot_download('${EMBEDDING_MODEL:-BAAI/bge-m3}'))"
fi
