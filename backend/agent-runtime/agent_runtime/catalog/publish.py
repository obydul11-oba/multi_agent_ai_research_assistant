"""Publishes the tool catalog and agent manifests to the Core (blueprint Ch.9.4 "CI publishes manifests").

Usage (from backend/agent-runtime):
    uv run python -m agent_runtime.catalog.publish --api http://localhost:8080 \\
        --key ../../.secrets/ci-publisher.key.pem [--activate] [--check-only] [--export-schemas DIR]

Order: validate everything offline, publish tools (agent grants reference them), publish agents, then optionally
activate (set current version + enable). Publishing is idempotent: the same manifest twice is harmless.
Exit code 0 on success, 1 on validation or HTTP failure.
"""
import argparse
import json
import sys
from pathlib import Path

import httpx

from agent_runtime.catalog import manifests as m
from agent_runtime.catalog.service_token import mint_from_file

ISSUER = "ci-publisher"
SCOPES = ["catalog:publish"]


def validate() -> list[m.AgentManifest]:
    vocab = m.load_vocabulary()
    loaded = m.load_manifests()
    errors = [p for manifest in loaded for p in m.problems(manifest, vocab)]
    if errors:
        raise SystemExit("manifest validation failed:\n  " + "\n  ".join(errors))
    return loaded


def export_schemas(loaded: list[m.AgentManifest], out: Path) -> list[Path]:
    """Writes contracts/agents/<id>/<major>/{input,output}.schema.json so other languages can consume them."""
    written = []
    for manifest in loaded:
        c = manifest.config
        input_model, output_model = m.AGENT_SCHEMAS[c.id]
        target = out / c.id / m.schema_major(c.version)
        target.mkdir(parents=True, exist_ok=True)
        for name, model in (("input", input_model), ("output", output_model)):
            path = target / f"{name}.schema.json"
            path.write_text(json.dumps(model.model_json_schema(), indent=2, sort_keys=True) + "\n")
            written.append(path)
    return written


def publish(client: httpx.Client, loaded: list[m.AgentManifest], activate: bool) -> dict:
    tools = client.post("/internal/v1/admin/tool-manifests", json={"tools": m.tool_payloads()})
    tools.raise_for_status()
    agents = client.post("/internal/v1/admin/agent-manifests",
                         json={"agents": [m.agent_payload(x) for x in loaded]})
    if agents.status_code >= 400:
        raise RuntimeError(f"agent publish failed: HTTP {agents.status_code} {agents.text}")
    report = {"tools": tools.json(), "agents": agents.json(), "activated": []}
    if activate:
        for x in loaded:
            r = client.post(f"/internal/v1/admin/agents/{x.config.id}/activate",
                            json={"version": x.config.version})
            r.raise_for_status()
            report["activated"].append(f"{x.config.id}@{x.config.version}")
    return report


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--api", default="http://localhost:8080")
    ap.add_argument("--key", type=Path, help="ES256 private key PEM of the ci-publisher service")
    ap.add_argument("--activate", action="store_true", help="set each published version current and enable it")
    ap.add_argument("--check-only", action="store_true", help="validate manifests and exit")
    ap.add_argument("--export-schemas", type=Path, help="write JSON schemas to this directory and exit")
    args = ap.parse_args(argv)

    loaded = validate()
    print(f"validated {len(loaded)} manifests and {len(m.TOOLS_BY_ID)} tools")
    if args.export_schemas:
        for path in export_schemas(loaded, args.export_schemas):
            print(f"wrote {path}")
        return 0
    if args.check_only:
        return 0
    if not args.key:
        ap.error("--key is required to publish")
    token = mint_from_file(args.key, ISSUER, SCOPES)
    with httpx.Client(base_url=args.api, headers={"Authorization": f"Bearer {token}"}, timeout=30) as client:
        try:
            report = publish(client, loaded, args.activate)
        except (httpx.HTTPError, RuntimeError) as e:
            detail = e.response.text if isinstance(e, httpx.HTTPStatusError) else ""
            print(f"publish failed: {e} {detail}", file=sys.stderr)
            return 1
    print(json.dumps(report, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
