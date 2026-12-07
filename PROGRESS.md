# Progress

Read this first in every session, then `SPEC_INDEX.md`. Continue with the first unit not marked DONE.
Toolchain: `source scripts/env.sh` before any Java/Maven/uv command.

## Unit status

| Unit | Title | Status |
|---|---|---|
| U00 | Environment and repository bootstrap | DONE |
| U01 | Database and backend skeleton | DONE |
| U02 | Authentication and users | DONE |
| U03 | Projects, membership, access guard, notes | DONE |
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

**Backend test suite (2026-12-07, Docker available):** 104 tests, 0 failures, 0 skipped
(`cd backend/api && mvn -B clean test`).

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

**Completed 2026-12-07** after Docker 29.1.3 + Compose 2.40.3 were installed (Ubuntu packages): `check-env.sh` exits 0,
`dev-up.sh` brings all three services up healthy, `smoke-infra.sh` passes (PostgreSQL 18, pgvector 0.8.7, cosine
distance check, Redis Streams round-trip, S3 bucket + put/get/delete, anonymous access 403).

**Next unit**: U01, database and backend skeleton.

## U01: Database and backend skeleton

**Built**
- `db/migration/V1__core_schema.sql`: the Appendix B DDL (30 tables, pgvector HNSW, composite project keys).
  Packaged into the API jar as `classpath:db/migration`; Flyway runs it on start-up.
- `backend/api`: Spring Boot 4.2.0 on Java 25 (Maven). Starters: webmvc, validation, jdbc, data-jpa
  (`ddl-auto=validate`), flyway (+ `flyway-database-postgresql`), actuator; virtual threads on.
- The 12 modules from Ch.7.1 exist as packages (`package-info.java` states ownership and "must not" rules).
- `common`: `domain.ApiException` / `ErrorCodes` (stable codes, Ch.20.2), `domain.AuditEvent`,
  `web.ApiExceptionHandler` (RFC 9457 `application/problem+json`, `type=urn:rw:error:<CODE>`, `code`, `errors[]`,
  also for Spring's own 400/404/405/415 errors; 500s never leak detail), `service.AuditService`,
  `repository.AuditRepository` (append-only `audit_log`).
- Layer convention per module: `web` (presentation) -> `service` (business) -> `repository` (data), plus `domain`.
- Tests:
  - `ArchitectureTest` (13 ArchUnit rules): three layers, no HTTP or SQL types in services, pure domain, no module
    cycles, `common` depends on no module, knowledge never depends on execution, recommendation never depends on
    execution, storage never depends on project, stereotypes live in the right layer.
  - `ApiExceptionHandlerTest` (6), `AuditEventTest` (3): run without a database.
  - `SchemaIntegrationTest` (7, Testcontainers `pgvector/pgvector:0.8.7-pg18`): 30 tables + extensions + PG >= 18,
    Appendix B cross-project isolation (SQLSTATE 23503), Ch.15.9 hybrid search (project 1 hit, project 2 empty),
    case-insensitive email uniqueness, audit insert, `/actuator/health` UP, unknown route returns problem JSON
    (401 anonymous, 404 signed in). Skipped, not failed, when Docker is absent.

**Verification done without Docker** (ad hoc, not committed): the migration, the Appendix B isolation test and the
hybrid search were run on PostgreSQL 16 + pgvector from the `pgserver` pip package. Result: 30 tables, isolation
PASS, hybrid search returned the project 1 chunk and no rows for project 2. That build lacks `citext`, so a
plain-text `citext` domain was substituted for that check only.

**Run and test**
```bash
source scripts/env.sh
(cd backend/api && mvn -B test)       # integration tests need Docker; they are skipped without it
scripts/dev-up.sh && scripts/run-api.sh   # API on :8080, Flyway migrates; then: curl localhost:8080/actuator/health
```

**Completed 2026-12-07**: all integration tests pass on Testcontainers, and `run-api.sh` started against the Compose
database, with Flyway applying V1 (real `citext`) in 83 ms.

**Next unit**: U02, authentication and users.

## U02: Authentication and users

**Built** (blueprint Ch.20.3, Ch.25.1, ADR-012)
- Endpoints `POST /api/v1/auth/register` (201), `POST /auth/login` (200 + `rw_session` cookie + `csrfToken`),
  `POST /auth/logout` (204), `GET /auth/me`, `PATCH /auth/me` (display name; known preference keys only).
- Argon2id via `Argon2PasswordEncoder(16, 32, 1, 19 MiB, 2)` (OWASP minimum), with BouncyCastle 1.87; hashes are
  upgraded on login if parameters change.
- Password policy: 12-128 code points, not in a bundled breached list (46k entries of 12+ characters from SecLists
  xato-net 1M, gzipped resource), must not contain the email's local part.
- Server-side sessions in Redis (Spring Session, namespace `rw:session`), cookie `rw_session` HttpOnly, Secure,
  SameSite=Lax; idle timeout 12 h; 7-day absolute timeout and immediate revocation of disabled accounts in
  `ActiveSessionFilter`; session id rotated at login.
- CSRF: session-stored token, plain (unmasked) value returned in login and `/me` bodies, sent back in `X-CSRF-Token`;
  register and login are exempt. Deny-by-default authorisation; 401 `UNAUTHENTICATED` / 403 `CSRF_INVALID` or
  `INSUFFICIENT_ROLE` as problem JSON (also for filter-level errors). CSP, nosniff, frame DENY, no-referrer headers.
- Rate limits in Redis (`common.repository.RedisRateLimiter`, atomic Lua): register 10/IP/hour; login 30/IP/15 min;
  5 failed logins per account per 15 min, then 429 with `Retry-After`. Failures for unknown email, wrong password
  and disabled account give one identical 401 `BAD_CREDENTIALS`; unknown emails still run Argon2 against a dummy hash.
- Audit rows: `auth.register`, `auth.login` (ALLOWED/DENIED with reason), `auth.logout`.
- `user` module: `User`, `Preferences` (citationStyle, languageLevel, answerLength), `UserRepository` (JdbcClient),
  `UserService`. `auth` module: `AuthService`, `PasswordPolicy`, `PasswordConfig`, `SecurityConfig`,
  `SessionManager`, `ActiveSessionFilter`, `AuthController`.

**Tests**: 61 total, 52 pass without Docker, 9 skipped (Testcontainers).
- `AuthServiceTest` (9), `PasswordPolicyTest` (6), `PreferencesTest` (2): no infrastructure.
- `AuthWebTest` (13): the real security filter chain over MockMvc with mocked services: CSRF required and forged
  tokens rejected, session-id rotation, logout, disable revocation, 7-day expiry, 401 vs 403, headers, deny-by-default.
- `AuthIntegrationTest` (2, Testcontainers PostgreSQL + Redis): full lifecycle, cookie attributes, `rw:session:*`
  keys in Redis, audit trail, disabling revokes a live session. **Skipped until Docker exists.**

**Verified live without Docker** (2026-12-07, ad hoc in the scratchpad, not committed): the packaged jar ran against
Valkey 9.2.1 and PostgreSQL 16 + pgvector (pgserver binaries over TCP, schema applied by hand with a citext
stand-in, Flyway off). curl confirmed register 201, breached password 400, duplicate 409, anonymous `/me` 401,
bad login 401, login 200 with `Set-Cookie: rw_session=...; Secure; HttpOnly; SameSite=Lax`, `/me` 200, PATCH
without CSRF 403, with CSRF 200, unknown preference 400, logout 204 and then 401, Argon2id `m=19456,t=2,p=1`
in the DB, audit rows written, session stored as `rw:session:sessions:<id>` with TTL 43200 s, disabling the account
revoked the session (401), 6th failed login 429 with `Retry-After: 900`.
This run caught one bug, now fixed: Boot 4 renamed `spring.session.redis.namespace` to
`spring.session.data.redis.namespace`.

**Run and test**
```bash
source scripts/env.sh
(cd backend/api && mvn -B test)
scripts/dev-up.sh && scripts/run-api.sh
curl -i -H 'Content-Type: application/json' -d '{"email":"r@example.org","password":"correct horse battery staple","displayName":"Rima"}' localhost:8080/api/v1/auth/register
```

**Completed 2026-12-07** with Docker. The first Testcontainers run found one more bug, now fixed: the cookie
attributes in `server.servlet.session.cookie.*` are applied by Spring Boot only when an embedded server is configured,
so under MockMvc the session cookie was named `SESSION` without HttpOnly/Secure/SameSite. The cookie is now built by an
explicit `CookieSerializer` bean in `SecurityConfig` (`rw.session.cookie-secure`), so its attributes no longer depend
on how the app is run. The real server still sends `rw_session=...; Path=/; Secure; HttpOnly; SameSite=Lax`.

**Next unit**: U03, projects, membership, access guard, notes.

## U03: Projects, membership, access guard, notes

**Built** (blueprint Ch.15.7, Ch.17.9, Ch.20.4, Ch.20.11 notes, App. D ProjectAccess)
- `project.service.ProjectAccess`: the single guard for project-scoped work. Non-member or soft-deleted: 404
  `NOT_FOUND` (never 403). Role too low: 403 `INSUFFICIENT_ROLE`. `requireActive` also gives 409 `PROJECT_ARCHIVED`.
  Every denial is audited (`project.access` DENIED) in its own transaction (`AuditService.recordIndependently`).
- Projects: `POST /api/v1/projects` (201, Location, ETag; OWNER membership in the same transaction; at most 100
  owned projects, 409 `PROJECT_LIMIT`, serialised by an advisory lock), `GET /projects` (keyset pagination
  `limit`/`cursor`, `status` filter; default ACTIVE + ARCHIVED), `GET /projects/{id}` (Viewer; counts of documents,
  approved findings, sources, notes; ETag), `PATCH /projects/{id}` (Editor, ACTIVE, `If-Match` required: 428 if
  missing, 412 `VERSION_CONFLICT` if stale; empty string clears an optional field), `POST /archive`, `POST /unarchive`
  (Owner; archive refused with 409 `ACTIVE_EXECUTIONS`), `DELETE /projects/{id}` (Owner, `confirmName` must match
  exactly else 400 `CONFIRMATION_MISMATCH`; 202 `PENDING_DELETION` + `purgeAfter` = deletion + 30 days).
- Notes: `POST/GET /projects/{id}/notes`, `GET/PATCH/DELETE /notes/{noteId}`; Viewer reads, Editor writes on ACTIVE
  projects; `visibleToAgents` defaults true; optional `messageRefId` must be a message of the same project.
- `common`: `Page` (limit 1-100, default 20), `Cursor` (opaque keyset cursor, microsecond-exact), `Preconditions`
  (If-Match / ETag), `AuditService.recordIndependently`.
- `auth.service.AuthLimits` (`rw.auth.limits.*`): auth rate limits are now configurable; defaults unchanged.
  `src/test/resources/application-test.yml` raises the per-IP limits for integration tests.
- `scripts/smoke-api-projects.py`: stdlib-only smoke test against any running API.

**Tests**: 102 total, 88 pass without Docker, 14 skipped (Testcontainers).
- `ProjectAccessTest` (11, incl. the 9-cell role matrix), `ProjectServiceTest` (10), `PreconditionsAndCursorTest` (3),
  `ProjectWebTest` (12, real security chain, services mocked).
- `ProjectIsolationIntegrationTest` (4, Testcontainers): `everyRouteWithAnIdIsInTheIsolationTable` compares the
  registered handler mappings with the isolation table, so **any new route with an id fails the build until it is
  added**; the outsider gets 404 on all 10 routes and changes nothing; cross-project note access; role matrix and
  archived read-only; versioning, pagination, deletion.

**Verified live without Docker** (same scratchpad Valkey + PostgreSQL 16 setup as U02): `smoke-api-projects.py` passed
33/33 (all 10 routes 404 for the outsider, owner data untouched, list hides the project, 428/412/ETag, counts,
disjoint pages, archive/409/unarchive, delete flow) and a role check passed 6/6 (viewer reads, cannot write; editor
writes notes, cannot archive or delete; shared project appears in the viewer's list). Audit showed 11
`project.access` DENIED rows (10 outsider routes + the owner's 404 on the deleted project).

**Run and test**
```bash
source scripts/env.sh
(cd backend/api && mvn -B test)
scripts/dev-up.sh && scripts/run-api.sh        # in another terminal:
scripts/smoke-api-projects.py http://localhost:8080
```

**Completed 2026-12-07** with Docker. The first Testcontainers run of the isolation suite found that an outsider's
PATCH without `If-Match` got 428 before the access check (no existence leak, since 428 does not depend on the id,
but the guard must answer first). Now the controller only parses `If-Match` (`Preconditions.optionalVersion`) and
`ProjectService.update` enforces it after `ProjectAccess`, so outsiders get 404 on every route. The smoke script now
sends the outsider's PATCH without `If-Match` too. `smoke-api-projects.py` passed 33/33 against the Compose stack.

**Next unit**: U04, agent registry and tool catalog.

## Deviations (from blueprint or master prompt)

| # | Unit | Deviation | Reason |
|---|---|---|---|
| D1 | all | Layout `frontend/`, `backend/api/`, `backend/agent-runtime/` instead of `apps/web`, `apps/api`, `apps/agent-runtime` | User's master prompt |
| D2 | U00 | Toolchain on PATH via `source scripts/env.sh`, not the shell profile | Editing `~/.bashrc` was not permitted; the user can add the line themselves |
| D3 | U00 | npm instead of pnpm | pnpm not installed; the master prompt allows either |
| D4 | U00 | Versions: Spring Boot 4.2.0 (blueprint suggests 4.2 or the latest 4.1), pgvector 0.8.7, Redis 8.12.1, SeaweedFS 4.56 | Latest available on 2026-12-07; all within the blueprint's stated lines |
| D5 | U01 | Each module is split into `web` / `service` / `repository` / `domain` sub-packages, so blueprint paths such as `project/ProjectAccess.java` become `project/service/ProjectAccess.java` | Three-layer rule from the master prompt |
| D6 | U01 | `ApiException` carries the status as `int`, not Spring `HttpStatus` (blueprint App. D) | Business layer must not import HTTP types |
| D7 | U01 | Java 25 + Boot 4.2.0, not App. D's `pom.xml` (Java 21 + Boot 4.1.3) | Ch.18 recommends Java 25 and starting on 4.2 |
| D8 | U02 | `users` uses `JdbcClient`, not JPA, although Ch.17.7 suggests JPA for ordinary aggregates | `citext` + `jsonb` columns and `ddl-auto=validate` make the JPA mapping fragile; JPA will be used where it fits cleanly |
| D9 | U02 | CSRF token is returned unmasked (`CsrfTokenRequestAttributeHandler`), not Spring Security's default XOR-masked form | The SPA echoes the value from the JSON body; responses are same-origin JSON, so BREACH-style masking adds little |
| D10 | U03 | `DELETE /projects/{id}` takes a JSON body (`confirmName`), as Ch.20.4 specifies, although some HTTP tooling drops DELETE bodies | Blueprint contract kept; the web client sends it |

## Assumptions

| # | Unit | Assumption |
|---|---|---|
| A1 | U00 | Python runtime will pin CPython 3.12 via uv in U05 (system Python is 3.14; 3.12 is safest for Docling/torch wheels). Re-check then. |
| A3 | U01 | `execution_attempts`, `execution_events`, `tool_execution_logs`, `llm_usage` keep the blueprint's shape (no `project_id`). They are reachable only through `agent_executions`, which is project-scoped, and only Java writes them. Revisit if row-level security (Phase 8) needs it. |
| A4 | U02 | Register and login are exempt from CSRF (there is no session to bind a token to yet); SameSite=Lax plus JSON content type limit login CSRF. |
| A5 | U02 | Email verification and password reset (Ch.25.1) are deferred to U21: they need an email provider and two token tables that the blueprint schema lacks. New accounts are ACTIVE immediately. |
| A6 | U02 | `EMAIL_TAKEN` returns 409 as Ch.20.3 specifies; the "generic message by email in production" variant waits for the email provider (A5). |
| A7 | U02 | Allowed preference values: citationStyle apa/ieee/harvard/mla/chicago; languageLevel simple/standard/expert; answerLength short/medium/long. |
| A8 | U02 | Client IP for rate limits is `request.getRemoteAddr()`; trusted forwarded headers are configured with the proxy in U21. |
| A9 | U03 | Project limit: 100 owned, non-deleted projects per user (O-5 leaves quotas open). |
| A10 | U03 | `ProjectRepository` reads `agent_executions`, `documents`, `research_findings`, `project_sources` for read-only counters and the active-execution check. Revisit in U06 (execution module may expose a query service instead). |
| A11 | U03 | Member management (invite, change role, remove) is not built: sharing is post-MVP (FR-16 "P", Ch.32.2). The guard and schema already support all three roles. |
| A12 | U03 | Project purge job (hard delete after 30 days, objects and checkpoints included, Ch.17.8) is deferred to U21. Soft-deleted projects are invisible to every route now. |
| A13 | U03 | Archived projects: every read works; every write (PATCH, notes) gives 409 PROJECT_ARCHIVED. Unarchive and delete stay allowed for the owner. |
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
| No tables for email-verification / password-reset tokens (Ch.25 requires them) | Deferred to U21 (A5) |
| `execution_attempts`, `execution_events`, `tool_execution_logs`, `llm_usage` lack `project_id` | Decided in U01: keep (A3) |
| Out-of-scope recommendation: empty list (Ch.8) vs 422 OUT_OF_SCOPE (Ch.20) | U08 |
| Active quota counts CREATED/QUEUED/RUNNING; `ix_exec_active` also includes WAITING_FOR_USER | U06 |
| Per-conversation one-active-execution limit missing from the example service | U06 |
| Appendix D `pom.xml` says Java 21 + Boot 4.1.3; stack says Java 25 + Boot 4.2 | Decided in U01: 25 + 4.2.0 (D7) |

## Known issues

- VS Code's Java extension can compile into `backend/api/target/classes` in the background; if Maven reports
  "Unresolved compilation problems", run `mvn clean test`.
- Maven prints a JNA "restricted method" warning on Java 25 (from Testcontainers); harmless.
