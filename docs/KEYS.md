# Keys and configuration variables

All values live in `.env` (git-ignored). `.env.example` lists every variable with a safe default.
**No key is needed to run the system**: the defaults use the fake LLM provider and fake embeddings.

| Variable | Needed? | Used from | How to get it |
|---|---|---|---|
| `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `POSTGRES_PORT` | Yes (any local value) | U00 | Choose locally. Change the password outside development. |
| `REDIS_HOST`, `REDIS_PORT` | Yes (defaults localhost:6379) | U00/U02 | — |
| `API_PORT` | No (default 8080) | U01 | — |
| `SESSION_COOKIE_SECURE` | No (default `true`) | U02 | Keep `true`. Browsers accept Secure cookies on http://localhost; set `false` only for another plain-HTTP dev host. |
| `RW_CI_PUBLISHER_PUBLIC_KEY`, `RW_AGENT_RUNTIME_PUBLIC_KEY` | Yes for `/internal/**` | U04 | ES256 public keys (PEM) of the CI publisher and the agent runtime. Locally: `scripts/gen-dev-keys.sh` writes key pairs to `.secrets/` (git-ignored) and `scripts/run-api.sh` exports the public halves. Production: from a secret manager. Blank = that service is refused. |
| `RW_CORE_API_PRIVATE_KEY`, `RW_CORE_API_PUBLIC_KEY` | Yes for more than one API instance | U06 | The Core's own ES256 key pair (PEM): signs execution grant tokens, and from U08 the service tokens it sends to the runtime. Locally `gen-dev-keys.sh` writes the `core-api` pair and `scripts/run-api.sh` exports both. Blank = a throw-away pair per start (one instance only; grants die with a restart). Production: secret manager. |
| `RW_DAILY_COST_CAP_MICRO_USD` | No (5000000 = 5 USD) | U06 | Model spending per user per UTC day before new runs get 429 COST_CAP. |
| `RW_EXECUTION_SCHEDULING` | No (`true`) | U06 | Runs the outbox relays (agent runs, and from U09 ingestion), lease reaper, deadline sweeper, reconciler, document purge and upload sweeper in this API instance. |
| `RUNTIME_URL` | No (http://localhost:8000) | U08 | Where the API reaches the Python runtime's internal API (intent analysis). If it is unreachable or slower than 8 s, recommendations use the rules fallback. The runtime accepts the API's calls only if its `CORE_API_PUBLIC_KEY` matches the API's `RW_CORE_API_PRIVATE_KEY`. |
| `RW_RECOMMENDATIONS_PER_HOUR` | No (30) | U08 | Recommendation requests per user per hour before 429. |
| `API_URL` | No (default http://localhost:8080) | U04 | Target of `scripts/publish-catalog.sh`. |
| `S3_ENDPOINT`, `S3_REGION`, `S3_BUCKET`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `S3_PORT` | Yes (any local value) | U00 | Choose locally; SeaweedFS is configured from these at start. From U09 the API signs upload and download URLs with the same access key; `S3_ENDPOINT` is where the API reaches storage. Production: a secret manager, and a key limited to the one bucket. |
| `S3_PUBLIC_ENDPOINT` | No (= `S3_ENDPOINT`) | U09 | Host written into presigned URLs, which the browser and the ingestion workers open. Set it when the API reaches storage under an internal name. |
| `S3_CREATE_BUCKET` | No (`true`) | U09 | The API creates `S3_BUCKET` at start if it is missing. Set `false` where infrastructure provisions the bucket. |
| `RW_MAX_DOCUMENTS_PER_PROJECT`, `RW_MAX_DOCUMENT_BYTES_PER_PROJECT` | No (500, 5368709120 = 5 GiB) | U09 | Upload quota per project (409 QUOTA_EXCEEDED). Files are limited to 50 MB each by the blueprint. |
| `CORE_API_PUBLIC_KEY` | Yes for runtime `/internal/**` | U05 | ES256 public key the runtime uses to verify Core service tokens. Locally `gen-dev-keys.sh` writes the `core-api` pair to `.secrets/` and `scripts/run-runtime.sh` exports the public half. Blank = every call refused. |
| `AGENT_RUNTIME_PRIVATE_KEY` | Yes for the worker | U07 | ES256 private key (PEM) the worker signs its calls to the Core with (`iss=agent-runtime`); the API holds the public half (`RW_AGENT_RUNTIME_PUBLIC_KEY`). Locally `gen-dev-keys.sh` writes the pair to `.secrets/` and `scripts/run-worker.sh` exports it. Production: secret manager. |
| `CORE_API_URL` | No (http://localhost:8080) | U07 | Where the worker reaches the Core's internal API. |
| `REDIS_URL` | No (redis://localhost:6379/0, built from `REDIS_HOST`/`REDIS_PORT` by `run-worker.sh`) | U07 | Redis holding the agent command stream and cancel flags. |
| `WORKER_CONCURRENCY`, `WORKER_HEARTBEAT_S`, `WORKER_RESULT_RETRY_S`, `WORKER_RECLAIM_IDLE_S`, `WORKER_ID` | No (4, 15, 600, 120, `<host>-<pid>`) | U07 | Worker tuning (Ch.13.3, Ch.19.7). |
| `INTENT_TIMEOUT_S` | No (7) | U08 | Runtime-side budget for one intent analysis; must stay under the API's 8 s read timeout. |
| `RUNTIME_PORT` | No (default 8000) | U05 | Port of the Python runtime (bound to 127.0.0.1). |
| `RUNTIME_DB_USER`, `RUNTIME_DB_PASSWORD` | Yes (any local value) | U05 | Role Flyway V3 creates for LangGraph checkpoints (schema `agent_rt` only). Change the password outside development. |
| `LLM_PROVIDER` | Yes | U05 | `fake` (default, free, deterministic), `anthropic`, or `openai_compatible`. |
| `LLM_MODEL_FAST`, `LLM_MODEL_REASONING` | Only for a real provider | U05 | Model ids behind the blueprint's `fast` / `reasoning` aliases. |
| `LLM_EFFORT_FAST`, `LLM_EFFORT_REASONING` | No (low / high) | U05 | Anthropic effort per alias. |
| `LLM_TIMEOUT_S` | No (120) | U05 | Per-request timeout for real providers. |
| `LLM_ANTHROPIC_FALLBACKS` | No (`true`) | U05 | Server-side refusal fallbacks for Claude models that support them; `false` turns them off. |
| `ANTHROPIC_API_KEY` | Only if `LLM_PROVIDER=anthropic` | U05 | First choice: run `ant auth login` (browser sign-in to a Claude Console account) and leave this blank. Otherwise create a key in the Claude Console → API keys. Billed per token, separately from a Claude subscription. |
| `LLM_BASE_URL`, `LLM_API_KEY` | Only if `LLM_PROVIDER=openai_compatible` | U05 | Any OpenAI-compatible endpoint, e.g. a local Ollama at `http://localhost:11434/v1` (key can be blank). |
| `EMBEDDING_PROVIDER`, `EMBEDDING_MODEL` | No (`fake`, `BAAI/bge-m3`) | U10 | `fake` (default: hash-based, deterministic, no download) or `bge-m3` (local, no key; `scripts/fetch-models.sh --bge` installs it and downloads about 2.3 GB). The model name is stored with every vector; changing it needs re-embedding. |
| `EMBEDDING_DEVICE`, `EMBEDDING_BATCH` | No (library default, 32) | U10 | Device for BGE-M3 (`cpu`, `cuda`) and texts per embedding call. |
| `VERIFICATION_ENABLED` | No (`true`) | U11 | Evidence verification after each run (Ch.24.3): one `fast`-alias LLM call judges every quote, plus a numeric check. `false` leaves every verdict UNCHECKED (nothing is downgraded). Uses the LLM provider's key, no key of its own; with `LLM_PROVIDER=fake` a word-overlap judge stands in. |
| `PDF_PARSER` | No (`auto`) | U10 | `auto` uses Docling when installed (`scripts/fetch-models.sh`), else `pypdf`; `docling` or `pypdf` forces one. |
| `DOCLING_ARTIFACTS_PATH` | No | U10 | Folder of the Docling models; `scripts/run-ingestion-worker.sh` sets it to `backend/agent-runtime/models/docling` when that exists. |
| `PARSER_TIMEOUT_S`, `PARSER_MEMORY_MB` | No (600, 0 = no limit) | U10 | Time and address-space limit of one parse in its sandboxed process. |
| `MALWARE_SCANNER`, `CLAMD_HOST`, `CLAMD_PORT` | No (`none`, localhost, 3310) | U10 | `clamav` scans each upload through a clamd daemon (run one yourself, e.g. the `clamav/clamav` image); `none` records the file as not scanned. |
| `INGEST_CONCURRENCY`, `INGEST_PROGRESS_S` | No (1, 30) | U10 | Documents one ingestion worker processes at once (parsing is CPU-heavy), and how often it renews its 120 s lease. |
| `SCHOLARLY_PROVIDER` | No (`fake`) | U12 | `fake` (default: deterministic made-up records under DOI prefix 10.5555, no network, no key) or `live` (OpenAlex, Crossref, DataCite and doi.org). |
| `OPENALEX_API_KEY` | Recommended with `live` | U12 | Free key from openalex.org (account settings). Without it, OpenAlex use is limited. |
| `OPENALEX_DAILY_SEARCHES` | No (1000) | U12 | OpenAlex searches allowed per UTC day across all workers; past it, search falls back to Crossref (DOI lookups are not counted). |
| `CROSSREF_MAILTO` | Recommended with `live` | U12 | A contact email; puts requests in Crossref's faster "polite" pool. No signup. Sent to Crossref only. |
| `DATASET_PROVIDER` | No (`fake`) | U19 | Dataset search for the Dataset Discovery agent: `fake` (default: six fixed records, no network) or `live` (DataCite, Zenodo and the Hugging Face Hub, queried in parallel). No keys: all three public APIs answer anonymously. |
| `SEMANTIC_SCHOLAR_API_KEY` | No | later | Not used yet: no Semantic Scholar adapter in U12 (D53). |
| `WEB_BASE_URL` | Yes in production (default http://localhost:3000) | U21 | Origin written into emailed links (verification, password reset). The public site address in production. |
| `RW_REQUIRE_EMAIL_VERIFICATION` | No (`false`; `true` in the `prod` profile) | U21 | `true`: sign-in answers 403 EMAIL_NOT_VERIFIED until the emailed link is opened (Ch.25.1). Accounts created before V9 count as verified. |
| `MAIL_PROVIDER`, `MAIL_FROM` | No (`log`) | U21 | `log` writes each account email, link included, to the API log (development only; the `prod` profile refuses it). `smtp` sends through `SMTP_*`. |
| `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_STARTTLS` | Only with `MAIL_PROVIDER=smtp` | U21 | Any SMTP relay (your mail provider's submission host, port 587, STARTTLS, its credentials). Locally Mailpit (`infra/compose.yaml`): localhost:1025, no login, no TLS; UI at http://localhost:8025. Production: password from the secret manager (`smtp_password` file). |
| `FORWARD_HEADERS_STRATEGY` | No (`none`; `native` in the `prod` profile) | U21 | `native`: the client address and scheme come from `X-Forwarded-*` sent by a proxy on a private address (Tomcat's internal-proxy ranges), so per-IP limits see the real client. Keep `none` when the API is reached directly. |
| `SPRING_PROFILES_ACTIVE=prod` | Production | U21 | JSON (ECS) logs, management port 8081, API description off, verification required, SMTP, Secure cookie, forwarded headers. |
| `LOG_FORMAT` | No (`text`; `json` in the runtime image) | U21 | Runtime log format. JSON lines carry `traceId`, `executionId`, `attemptNo`, `projectId`, never document text or prompts. |
| `PARSE_NETWORK_ISOLATION` | No (`auto`) | U21 | `auto`: parse each PDF in an empty network namespace when the host permits unprivileged `unshare`, else proxy and offline settings only; `namespace`: refuse to start without it; `none`. In production the ingestion worker is also on a network with no internet route (D101). |
| `CHECKPOINT_RETENTION_DAYS` | No (37) | U21 | Checkpoint threads whose newest write is older are deleted hourly by the agent worker (D98). |
| `BREAKER_FAILURES`, `BREAKER_RESET_S` | No (5, 30) | U21 | Per-provider circuit breaker for scholarly and dataset sources: opens after this many consecutive failures, retries after this many seconds (Ch.26.2). |
| `RW_PROXY_SHARED_SECRET` (API) and `RW_PROXY_SECRET` (web app) | Only with the web app on Vercel | D102 | The same random value on both sides (`openssl rand -base64 32`; `scripts/prod-secrets.sh` writes `proxy_shared_secret`). The web app's `proxy.ts` sends each visitor's address with it, so the API's per-IP limits count visitors, not Vercel's servers. Blank on the API = ignored. Never a `NEXT_PUBLIC_` variable. |
| `API_ORIGIN`, `S3_PUBLIC_ORIGIN` (web app) | On Vercel | D102 | The backend's public API host and storage host (`https://api.example.org`, `https://files.example.org`). Read at build time. `S3_PUBLIC_ORIGIN` also turns on the pages' CSP and HSTS headers. See `frontend/.env.vercel.example`. |
| `API_SITE`, `STORAGE_SITE` | With `infra/compose.vercel.yaml` | D102 | Host names Caddy serves on the backend host (automatic HTTPS). |
| `DATABASE_URL`, `REDIS_HOST`/`REDIS_PORT`, `*_HOSTPORT`, `RW_PROCESS`, `PORT` | On Render (set by `render.yaml`) | D103 | Platform-style settings the container entrypoint turns into `DB_URL`, `RUNTIME_DATABASE_URL`, `REDIS_URL` and `http://` service URLs (`CORE_API_URL`, `RUNTIME_URL`); `RW_PROCESS` picks the runtime image's process (`api`, `agent-worker`, `ingestion-worker`). Values already set win. |
| Render service keys | On Render | D103 | `scripts/render-keys.sh` creates a new ES256 set in `.secrets/render/` and prints which file goes into which variable (`docs/runbooks/deploy-render.md`). |
| `*_FILE` (e.g. `POSTGRES_PASSWORD_FILE`, `S3_SECRET_KEY_FILE`, `ANTHROPIC_API_KEY_FILE`) | Production | U21 | The container entrypoint reads the named file into the variable without `_FILE`: secrets stay Docker secrets, never environment values in compose files or images. |

## Production secrets (infra/compose.prod.yaml)

`.env.production` (copy of `.env.production.example`, git-ignored) holds only non-secret settings. Secrets are files
in `SECRETS_DIR` (default `.secrets/prod/`, git-ignored); `scripts/prod-secrets.sh` creates random ones for a local
run. In a real deployment create them in your secret manager, one set per environment:

| File | What | How to get it |
|---|---|---|
| `postgres_password`, `runtime_db_password` | Database owner and checkpoint-role passwords | Generate (24+ random bytes). |
| `runtime_database_url` | `postgresql://rw_runtime:<password>@postgres:5432/<db>` | Built from the above. |
| `proxy_shared_secret` | Shared secret between the Vercel web app and the API (D102) | Generate; the same value goes into the Vercel variable `RW_PROXY_SECRET`. |
| `s3_secret_key` | Object storage secret (with `S3_ACCESS_KEY`) | Generate, or your object store's key limited to the bucket. |
| `smtp_password` | SMTP relay password | Your mail provider. Empty for Mailpit. |
| `anthropic_api_key` | Model key | Claude Console → API keys. Empty with `LLM_PROVIDER=fake`. |
| `core-api.key.pem` / `.pub.pem`, `agent-runtime.key.pem` / `.pub.pem`, `ci-publisher.pub.pem` | ES256 service identities | `scripts/gen-dev-keys.sh` shows the commands (`openssl ecparam -name prime256v1`); new pairs per environment, rotated on a schedule. The `ci-publisher` private key belongs to CI only. |
