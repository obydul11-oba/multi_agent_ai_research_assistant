# Deploy and release (blueprint Ch.30)

## Topology

`infra/compose.prod.yaml` is the first-release topology of Ch.30.1 on one host:

| Container | Image | Networks | Notes |
|---|---|---|---|
| proxy | caddy | edge | Only public entry. HTTPS (automatic with a host name), HSTS, CSP, `/internal`, `/actuator` and `/v3/api-docs` answer 404. `/api/*` → api, everything else → web |
| web | rw-web | edge | Next.js standalone server |
| api | rw-api | edge, internal, egress | `SPRING_PROFILES_ACTIVE=prod`: JSON logs, management port 8081, API docs off, email verification required, SMTP |
| runtime-api | rw-runtime | internal, egress | Intent analysis, embeddings |
| agent-worker | rw-runtime | internal, egress | LLM and scholarly providers |
| ingestion-worker | rw-runtime | internal only | Parses untrusted PDFs: no route to the internet (D101) |
| postgres, redis, storage | upstream | internal | Storage also published for presigned browser URLs |

## Secrets

Docker secrets (files) read by `infra/docker/secrets-entrypoint.sh` (`NAME_FILE` → `NAME`); nothing secret is in
`.env.production`, the images or the logs (Ch.25.1). Files in `SECRETS_DIR`:

| File | Used by |
|---|---|
| `postgres_password` | postgres, api |
| `runtime_db_password`, `runtime_database_url` | api (Flyway creates the role), runtime processes (checkpoints) |
| `s3_secret_key` | storage, api |
| `smtp_password` | api |
| `anthropic_api_key` | runtime processes (empty with `LLM_PROVIDER=fake`) |
| `core-api.key.pem`, `core-api.pub.pem`, `agent-runtime.key.pem`, `agent-runtime.pub.pem`, `ci-publisher.pub.pem` | service identity (Ch.19.6) |

Production: create them in the secret manager, separate per environment; rotate the ES256 keys and passwords on
a schedule (docs/KEYS.md). Locally, `scripts/prod-secrets.sh` writes random ones to `.secrets/prod/` (gitignored).

## Local production-like run

```bash
cp .env.production.example .env.production        # adjust SITE_ADDRESS / ports
scripts/prod-secrets.sh
docker compose --env-file .env.production -f infra/compose.prod.yaml --profile local up -d --build
# Publish the agent catalog (Ch.30.4). /internal is not reachable through the proxy, so the publisher runs on the
# internal network with the ci-publisher private key (kept by CI, not by any service):
docker run --rm --user "$(id -u)" --network rwprod_internal -v "$PWD/.secrets/ci-publisher.key.pem:/run/ci.key:ro" \
  --entrypoint python rw-runtime:dev -m agent_runtime.catalog.publish --api http://api:8080 --key /run/ci.key --activate
# Then the end-to-end check:
(cd backend/agent-runtime && uv run python ../../scripts/smoke-prod-stack.py http://localhost:8088)
```

## Release (Ch.30.4)

1. CI (`.github/workflows/ci.yml`): secret scan, lint, unit and contract tests, integration tests, image build and
   Trivy scan, end-to-end journeys with the fake LLM, red-team set.
2. Publish images tagged with the commit (`IMAGE_PREFIX`, `IMAGE_TAG`); pin base images by digest.
3. Staging: run migrations (the api runs Flyway at start), then `scripts/eval-recommendations.py` and the agent
   scorers with the real model (Ch.26.5: a release is blocked if a critical metric drops beyond tolerance).
4. Manual approval.
5. Production migrations are **expand only** (add columns and tables, never drop or rename in the same release);
   the contract step comes one release later.
6. Deploy the api, then the runtime (runtime-api, workers), then the web.
7. Workers drain on replacement: SIGTERM stops claiming new commands; running attempts get 30 s
   (`stop_grace_period` 40 s); anything unfinished is left unacknowledged and is reclaimed by another worker from
   its checkpoint.
8. Publish agent manifests (the `docker run … catalog.publish` command above) when they changed.
9. Smoke test (`scripts/smoke-prod-stack.py`).

## Health (Ch.26.3)

| Process | Liveness | Readiness |
|---|---|---|
| api | `:8081/actuator/health/liveness` | `:8081/actuator/health/readiness` (database, Redis) |
| runtime-api | `/internal/v1/health/live` | `/internal/v1/health/ready` (manifests, embedding model) |
| workers | `python -m agent_runtime.healthcheck worker|ingestion` (heartbeat key `rw:worker:{group}:{host}-{pid}` in Redis and consumer group joined) | same |

Liveness never depends on an external provider. Metrics: `:8081/actuator/prometheus`
(`--profile observability` starts Prometheus with `infra/observability/alerts.yml`).
