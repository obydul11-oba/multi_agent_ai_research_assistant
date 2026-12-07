# Progress

Read this first in every session, then `SPEC_INDEX.md`. Continue with the first unit not marked DONE.
Toolchain: `source scripts/env.sh` before any Java/Maven/uv command.

## Unit status

| Unit | Title | Status |
|---|---|---|
| U00 | Environment and repository bootstrap | PARTIAL: waiting for Docker install (needs sudo) |
| U01 | Database and backend skeleton | TODO |
| U02 | Authentication and users | TODO |
| U03 | Projects, membership, access guard, notes | TODO |
| U04 | Agent registry and tool catalog | TODO |
| U05 | Python runtime foundation | TODO |
| U06 | Execution backend | TODO |
| U07 | End-to-end worker | TODO |
| U08 | Recommendation engine | TODO |
| U09 | Documents and storage | TODO |
| U10 | Ingestion pipeline | TODO |
| U11 | Knowledge Hub | TODO |
| U12 | Research Discovery agent | TODO |
| U13 | Literature Review agent | TODO |
| U14 | Research Gap agent and handoffs | TODO |
| U15 | Frontend foundation | TODO |
| U16 | Frontend workspace | TODO |
| U17 | Frontend knowledge and results | TODO |
| U18 | Agents: Question/Hypothesis and Methodology | TODO |
| U19 | Agents: Dataset Discovery and Statistical Analysis | TODO |
| U20 | Agents: Academic Writing and Critical Reviewer | TODO |
| U21 | Hardening and production readiness | TODO |

## U00: Environment and repository bootstrap

**Built**
- Toolchain installed in the user's home (no sudo): Temurin JDK 25.0.5.1 (`~/.local/opt/jdk`),
  Maven 3.9.16 (`~/.local/opt/maven`), uv 0.13.13 (`~/.local/bin`). Already present: Node 26.14, npm 11.21,
  Python 3.14.4, git 2.53.
- Repo skeleton: `frontend/`, `backend/api/`, `backend/agent-runtime/`, `db/migration/`, `contracts/{openapi,messages}`,
  `infra/{docker,observability}`, `evals/{recommendation,retrieval,agents,redteam}`, `docs/{architecture,adr,runbooks}`, `scripts/`.
- Blueprint copied to `docs/architecture/blueprint-v1.0.pdf`.
- `infra/compose.yaml`: PostgreSQL 18 + pgvector 0.8.7, Redis 8.12.1 (AOF), SeaweedFS 4.56 (S3 on 8333, credentials
  generated from `.env` at start). All ports bound to 127.0.0.1, with health checks.
- Scripts: `env.sh`, `check-env.sh`, `dev-up.sh`, `dev-down.sh`, `smoke-infra.sh` (pgvector query, Redis Streams
  round-trip, S3 bucket create, put/get/delete, anonymous access refused).
- `.gitignore`, `.env.example`, `README.md`, `SPEC_INDEX.md`, `docs/KEYS.md`, this file.

**Run and test**
```bash
source scripts/env.sh && scripts/check-env.sh
scripts/dev-up.sh
scripts/smoke-infra.sh
```

**Blocking**: Docker Engine is not installed, and installing it needs sudo. See README "Installing Docker".
U00 becomes DONE when `check-env.sh` exits 0 and `smoke-infra.sh` passes.

**Next unit**: U01, database and backend skeleton.

## Deviations (from blueprint or master prompt)

| # | Unit | Deviation | Reason |
|---|---|---|---|
| D1 | all | Layout `frontend/`, `backend/api/`, `backend/agent-runtime/` instead of `apps/web`, `apps/api`, `apps/agent-runtime` | User's master prompt |
| D2 | U00 | Toolchain on PATH via `source scripts/env.sh`, not the shell profile | Editing `~/.bashrc` was not permitted; the user can add the line themselves |
| D3 | U00 | npm instead of pnpm | pnpm not installed; the master prompt allows either |
| D4 | U00 | Versions: Spring Boot 4.2.0 (blueprint suggests 4.2 or the latest 4.1), pgvector 0.8.7, Redis 8.12.1, SeaweedFS 4.56 | Latest available on 2026-12-07; all within the blueprint's stated lines |

## Assumptions

| # | Unit | Assumption |
|---|---|---|
| A1 | U00 | Python runtime will pin CPython 3.12 via uv in U05 (system Python is 3.14; 3.12 is safest for Docling/torch wheels). Re-check then. |
| A2 | U00 | Local storage bucket is created by `smoke-infra.sh`; from U09 the API creates it on start if missing. |

## Blueprint gaps to resolve in later units

Found during the first full read (details in the analysis of 2026-12-07):

| Gap | Resolve in |
|---|---|
| No internal endpoint to give the runtime project header, visible notes, approved findings/outputs, conversation summary | U06/U11 |
| No internal endpoints backing `pdf_reader` / `pdf_table_extractor` | U11/U13 |
| Who writes the rolling conversation summary is unspecified | U11 |
| Citation/DOI verification needs external calls but only Python may make them; no Core→runtime verify endpoint | U11/U12 |
| Mapping of claims → `research_findings.category` and Discovery output → `project_sources` unspecified | U11/U12 |
| No tables for email-verification / password-reset tokens (Ch.25 requires them) | U02 |
| `execution_attempts`, `execution_events`, `tool_execution_logs`, `llm_usage` lack `project_id` | U01 (decide) |
| Out-of-scope recommendation: empty list (Ch.8) vs 422 OUT_OF_SCOPE (Ch.20) | U08 |
| Active quota counts CREATED/QUEUED/RUNNING; `ix_exec_active` also includes WAITING_FOR_USER | U06 |
| Per-conversation one-active-execution limit missing from the example service | U06 |
| Appendix D `pom.xml` says Java 21 + Boot 4.1.3; stack says Java 25 + Boot 4.2 | U01 (use 25 + 4.2.0) |

## Known issues

None yet.
