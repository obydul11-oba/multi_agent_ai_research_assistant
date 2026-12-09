# Multi-Agent AI Research Workspace

A web workspace where a researcher creates projects, uploads papers, receives explained agent recommendations,
and runs specialised AI agents, one approved run at a time, against a shared, traceable body of project knowledge.

The design is fixed by the blueprint in [`docs/architecture/blueprint-v1.0.pdf`](docs/architecture/blueprint-v1.0.pdf).
[`SPEC_INDEX.md`](SPEC_INDEX.md) maps each build unit to the chapters it implements;
[`PROGRESS.md`](PROGRESS.md) tracks status, run commands, deviations and assumptions.

## Layout

```
frontend/                 Next.js web app (blueprint apps/web)
backend/api/              Spring Boot modular monolith, system of record (apps/api)
backend/agent-runtime/    Python runtime: agents, tools, ingestion (apps/agent-runtime)
db/migration/             Flyway scripts
contracts/                OpenAPI, stream message schemas, capability vocabulary
infra/                    Docker Compose, Dockerfiles, observability
evals/                    Labelled evaluation sets and runners
docs/                     Blueprint, ADRs, runbooks, KEYS.md
scripts/                  Developer scripts
```

## Prerequisites

| Tool | Version | Notes |
|---|---|---|
| JDK | 25 (Temurin) | Installed in `~/.local/opt/jdk` by U00 |
| Maven | 3.9+ | `~/.local/opt/maven` |
| Python | 3.12+ via uv | `~/.local/bin/uv` |
| Node.js / npm | current | system install |
| Docker Engine + Compose plugin | current | needs sudo to install; see below |

```bash
source scripts/env.sh        # put JDK, Maven and uv on PATH for this shell
scripts/check-env.sh         # verify everything is installed
```

Installing Docker on Ubuntu (once, needs your password):

```bash
sudo apt-get update && sudo apt-get install -y docker.io docker-compose-v2
sudo usermod -aG docker "$USER"    # then log out and back in, or reboot (Ubuntu 26.04 ships no newgrp/sg)
```

## Local infrastructure

```bash
scripts/dev-up.sh            # creates .env from .env.example if missing; starts Postgres+pgvector, Redis, SeaweedFS
scripts/smoke-infra.sh       # proves pgvector, Redis Streams and S3 storage work
scripts/dev-down.sh          # stop (add --wipe to delete all local data)
```

| Service | Address (localhost only) |
|---|---|
| PostgreSQL 18 + pgvector 0.8.7 | `localhost:5432` |
| Redis 8 | `localhost:6379` |
| SeaweedFS S3 API | `http://localhost:8333` |
| Mailpit (account emails with `MAIL_PROVIDER=smtp`) | UI `http://localhost:8025`, SMTP `localhost:1025` |

Publish the agent and tool catalog to a running API (validates offline first; idempotent):

```bash
scripts/run-api.sh                      # terminal 1 (creates dev service keys in .secrets/ on first run)
scripts/publish-catalog.sh --activate   # terminal 2
```

Ask for agent recommendations (Workflow B): with the API and `scripts/run-runtime.sh` running and the catalog
activated, `scripts/smoke-recommendations.py` ranks agents for a sample request. Without the runtime the API falls
back to keyword rules (`--fallback`).

Upload a document (Workflow A, steps 1-3): with the API running, `scripts/smoke-documents.py` registers a PDF, PUTs
it straight to object storage through the presigned URL, completes it (the API checks size, `%PDF` bytes and
SHA-256, then queues an INGEST command on `rw:ingestion-commands`), reads it back, deletes it and waits for the purge.

Process uploads into searchable chunks (Workflow A, steps 4-6): with the API running,

```bash
scripts/fetch-models.sh                 # once, optional: Docling and its models (~0.9 GB); else pypdf is used
scripts/run-ingestion-worker.sh         # terminal 2: reads rw:ingestion-commands, parses, chunks, embeds
(cd backend/agent-runtime && uv run python ../../scripts/smoke-ingestion.py)   # terminal 3
```

Run an agent end to end (fake LLM, no keys): with the API running and the catalog activated,

```bash
scripts/run-worker.sh                   # terminal 2: reads rw:agent-commands, runs agents, reports to the API
scripts/smoke-e2e-worker.py             # terminal 3: starts a Literature Review run and follows it to COMPLETED
```

Review findings and search project knowledge (Knowledge Hub): with the API, `scripts/run-runtime.sh`,
`scripts/run-worker.sh` and `scripts/run-ingestion-worker.sh` running,
`(cd backend/agent-runtime && uv run python ../../scripts/smoke-knowledge.py)` ingests a paper, runs Literature
Review twice and checks findings with verified evidence, review, sources, search, and the context of the second run.
Compare embedding models on your own labelled pairs with
`(cd backend/agent-runtime && uv run python -m agent_runtime.embeddings.benchmark benchmarks/sample-pairs.jsonl)`.

Compare papers (Literature Review): with all four processes running, `(cd backend/agent-runtime && uv run python
../../scripts/smoke-literature-review.py)` ingests two generated papers, reviews them document by document, checks
the comparison matrix and scores it against `evals/agents/literature-review/gold-sample.json`.

Find papers (Research Discovery): with the API and `scripts/run-worker.sh` running, `python3
scripts/smoke-discovery.py` runs a discovery and checks that its candidates arrive as CANDIDATE sources, verified,
without duplicates. By default the scholarly sources are fake (`SCHOLARLY_PROVIDER=fake`); set
`SCHOLARLY_PROVIDER=live` in `.env` to search OpenAlex and Crossref (see `docs/KEYS.md` for the optional
`OPENALEX_API_KEY` and `CROSSREF_MAILTO`).

Find research gaps and follow a handoff (Workflows D and E): with all four processes running and the catalog
activated, `(cd backend/agent-runtime && uv run python ../../scripts/smoke-research-gap.py)` reviews two papers,
approves findings, runs Research Gap (evidence-backed and speculative gaps with bounded coverage), then accepts its
proposal to search for papers: the Core maps it to Research Discovery, keeps only valid input fields and starts it
through the normal path. Proposals are listed at `GET /api/v1/projects/{id}/handoffs` and expire after 14 days.

Formulate questions and hypotheses, then design a study: with the API, runtime and agent worker running and the
catalog activated (`scripts/publish-catalog.sh --activate`),
`(cd backend/agent-runtime && uv run python ../../scripts/smoke-design-agents.py)` runs Question and Hypothesis on a
topic (every hypothesis a HYPOTHESIS finding, weak ones flagged), follows its handoff into Methodology and checks the
ethics flag. Score runs against the rubrics with two raters:
`(cd backend/agent-runtime && uv run python -m agent_runtime.evals.rubric ../../evals/agents/methodology/rubric.json ratings.json)`
(format: `evals/agents/question-hypothesis/ratings-sample.json`).

Analyse a CSV and find datasets: with the API, runtime and agent worker running and the catalog activated,
`(cd backend/agent-runtime && uv run python ../../scripts/smoke-data-agents.py)` uploads a CSV (the Core checks and
profiles it), runs Statistical Analysis on it (every number in the result comes from the statistics tool; assumption
checks, a Vega-Lite chart) and Dataset Discovery (licences copied from the repository records or UNKNOWN). Data files
are uploaded on a project's Documents page. Dataset search is fake by default; `DATASET_PROVIDER=live` queries
DataCite, Zenodo and the Hugging Face Hub (no keys). Check the statistics functions against reference values:
`(cd backend/agent-runtime && uv run python -m agent_runtime.evals.stats_reference ../../evals/agents/statistical-analysis/scenarios.json)`;
score a dataset run's fields:
`(cd backend/agent-runtime && uv run python -m agent_runtime.evals.dataset_fields gold.json output.json)`
(format: `evals/agents/dataset-discovery/gold-sample.json`).

Write and review: with all four processes running and the catalog activated,
`(cd backend/agent-runtime && uv run python ../../scripts/smoke-writing-agents.py)` fills the project's sources with
Research Discovery, revises a draft with Academic Writing (cites only project sources by key, marks what needs a
source, adds the disclosure) and reviews a draft and an uploaded paper with Critical Reviewer (issues located in the
text, no verdict, citations checked). Score runs with
`python -m agent_runtime.evals.writing_citations` and `python -m agent_runtime.evals.review_detection` (formats in
`evals/agents/academic-writing/` and `evals/agents/critical-reviewer/`).

Open the web app: with the API running, `scripts/run-web.sh` serves it at http://localhost:3000 (sign in, projects,
Ask, agents and their workspaces, documents, runs and results, knowledge, conversations, settings; it proxies `/api/*` to the API). Browser
uploads go straight to storage, which accepts the origins in `S3_CORS_ORIGINS`. Tests: `(cd frontend && npm test)`
for unit tests and, with the API, `scripts/run-runtime.sh`, `scripts/run-worker.sh` and
`scripts/run-ingestion-worker.sh` running, `(cd frontend && npx playwright install chromium && npm run e2e)` for the
browser journeys. After changing a public route, `scripts/export-openapi.sh` refreshes `contracts/openapi/public.yaml` and the
web client's types.

## Accounts, operations and production

Account emails: in development `MAIL_PROVIDER=log` writes verification and reset links to the API log and sign-in
does not wait for verification. `MAIL_PROVIDER=smtp RW_REQUIRE_EMAIL_VERIFICATION=true scripts/run-api.sh` sends
them to Mailpit and requires the link, as production does. Every API response carries `X-Trace-Id`; the same id is in
the audit log and on the worker's log lines of the run (`docs/runbooks/debugging.md`). Health:
`/actuator/health/liveness`, `/actuator/health/readiness`, metrics at `/actuator/prometheus`.

Hardening checks on the development stack (API started with `MAIL_PROVIDER=smtp FORWARD_HEADERS_STRATEGY=native`):

```bash
cd backend/agent-runtime
uv run python ../../scripts/smoke-hardening.py --worker-log worker.log   # email flows, trace, fault injection, headers
uv run python ../../scripts/load-test.py --users 8 --minutes 2            # latency, throughput, abuse limits
uv run python ../../scripts/eval-recommendations.py                       # Ch.29 recommendation metrics (153 requests)
```

Production-like stack: every process in a container behind Caddy, secrets as files, the ingestion worker without
internet (`docs/runbooks/deploy.md`):

```bash
cp .env.production.example .env.production && scripts/prod-secrets.sh
docker compose --env-file .env.production -f infra/compose.prod.yaml --profile local up -d --build
# publish the catalog (see the runbook), then:
(cd backend/agent-runtime && uv run python ../../scripts/smoke-prod-stack.py)        # http://localhost:8088
```

Web app on Vercel, backend on a Docker host: `infra/compose.vercel.yaml` and
[deploy-vercel](docs/runbooks/deploy-vercel.md). Backend on Render instead: `render.yaml` and
[deploy-render](docs/runbooks/deploy-render.md) (rehearse locally with `infra/render-sim.yaml`). Free, no card: backend on your laptop behind a Cloudflare
quick tunnel, `scripts/laptop-backend.sh` and [deploy-laptop-tunnel](docs/runbooks/deploy-laptop-tunnel.md).

Runbooks: [deploy](docs/runbooks/deploy.md), [backup and restore](docs/runbooks/backup-restore.md),
[debugging a run](docs/runbooks/debugging.md). Security: [risk register](docs/security/risk-register.md);
accessibility: [manual audit](docs/accessibility/manual-audit.md). CI: `.github/workflows/ci.yml`.

Start the Python agent runtime (internal only, port 8000):

```bash
scripts/run-runtime.sh                  # needs the API to have run once (Flyway creates its database role)
(cd backend/agent-runtime && uv run pytest && uv run lint-imports)
```

No API keys are needed to run anything: the LLM and embeddings default to deterministic fakes.
See [`docs/KEYS.md`](docs/KEYS.md).
