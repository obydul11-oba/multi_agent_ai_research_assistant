# Deploy: web app on Vercel, backend on a Docker host (D102)

Vercel runs the Next.js web app (`frontend/`). Everything else keeps running processes, queues and data that
Vercel cannot host: the Spring Boot API, the Python runtime API, the agent and ingestion workers, PostgreSQL with
pgvector, Redis and object storage. They run on one Docker host with `infra/compose.prod.yaml` plus the override
`infra/compose.vercel.yaml`, behind Caddy.

```
browser ──► Vercel (pages; /api/* rewritten) ──► https://api.example.org   Caddy ──► api ──► postgres, redis, runtime, workers
   └──── presigned upload/download ─────────────► https://files.example.org Caddy ──► storage
```

- The browser only talks to the Vercel origin for pages and `/api`, so the session cookie stays first-party
  (SameSite=Lax), CSRF works unchanged and live run updates need no CORS (Ch.20.1, D69).
- `frontend/src/proxy.ts` passes each visitor's address with a shared secret; the API's `TrustedProxyFilter` uses it
  for the per-IP limits only when the secret matches. Without it every visitor would share Vercel's addresses.
- Browsers upload files straight to `files.example.org` (presigned URLs, CORS for the Vercel origin).
- Live run updates are server-sent events through Vercel's rewrite. If a connection is cut, the browser reconnects
  and the API replays the missed events (`Last-Event-ID`), so nothing is lost; check once after the first deploy
  that a run's progress appears live.

Verified locally (2026-12-09) with `next build` / `next start` playing Vercel, the backend from both Compose files
and `scripts/smoke-prod-stack.py` through the web server: 26/26, plus an event stream through the rewrite.

## 1. Backend host

Needs: a Linux server with Docker (4 vCPU, 8 GB RAM, 50 GB disk is a reasonable start, Ch.30.6), ports 80 and 443
open, and two DNS names pointing at it, e.g. `api.example.org` and `files.example.org`.

```bash
git clone <your repository> && cd Multi_agent_research_assistant
cp .env.production.example .env.production
scripts/prod-secrets.sh            # random passwords and proxy_shared_secret in .secrets/prod/
scripts/gen-dev-keys.sh            # only if .secrets/*.pem is missing; then replace with new keys (below)
```

Edit `.env.production`:

| Setting | Value |
|---|---|
| `API_SITE` | `api.example.org` (Caddy gets its HTTPS certificate automatically) |
| `STORAGE_SITE` | `files.example.org` |
| `S3_PUBLIC_ENDPOINT` | `https://files.example.org` |
| `WEB_BASE_URL` | your Vercel address, e.g. `https://research-workspace.vercel.app` (emailed links, storage CORS) |
| `MAIL_FROM`, `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_STARTTLS` | your mail provider (verification and reset emails are required in production) |
| `LLM_PROVIDER`, `SCHOLARLY_PROVIDER`, ... | as in `docs/KEYS.md` |

Secrets (`.secrets/prod/`, never committed): put the SMTP password in `smtp_password` and, for a real model, the
key in `anthropic_api_key`. Create **new** ES256 key pairs for this environment instead of the development ones
(`docs/KEYS.md`, "Production secrets"); `prod-secrets.sh` copies the development keys only for a local test.

```bash
docker compose --env-file .env.production -f infra/compose.prod.yaml -f infra/compose.vercel.yaml up -d --build
# Publish the agent catalog (on the host; /internal is not reachable from outside):
docker run --rm --user "$(id -u)" --network rwprod_internal -v "$PWD/.secrets/ci-publisher.key.pem:/run/ci.key:ro" \
  --entrypoint python rw-runtime:dev -m agent_runtime.catalog.publish --api http://api:8080 --key /run/ci.key --activate
curl -s https://api.example.org/api/v1/agents -o /dev/null -w "%{http_code}\n"   # 401 = up (needs a session)
```

## 2. Vercel project

1. Vercel → Add New → Project → import the GitHub repository.
2. **Root Directory: `frontend`**. Framework: Next.js (detected; `frontend/vercel.json` pins it and `npm ci`).
3. Environment Variables (Production; copy from `frontend/.env.vercel.example`):

   | Name | Value |
   |---|---|
   | `API_ORIGIN` | `https://api.example.org` |
   | `RW_PROXY_SECRET` | the content of `.secrets/prod/proxy_shared_secret` on the backend host (mark Sensitive) |
   | `S3_PUBLIC_ORIGIN` | `https://files.example.org` |

4. Deploy. `API_ORIGIN` and `S3_PUBLIC_ORIGIN` are read at build time: change them → redeploy.
5. Open the site, create an account, open the emailed link, sign in, upload a PDF, run an agent.

Check the whole path from any machine with the repository:
```bash
(cd backend/agent-runtime && uv run python ../../scripts/smoke-prod-stack.py https://<your-vercel-domain>)
```
The last checks (`docker compose exec` probes) only work on the backend host itself.

## Preview deployments

Each Vercel preview has its own URL. Emailed links point to `WEB_BASE_URL` and storage accepts uploads only from that
origin, so previews against the production backend cannot upload or confirm accounts. Either point previews at a
staging backend (Preview-scoped `API_ORIGIN`, `RW_PROXY_SECRET`, `S3_PUBLIC_ORIGIN`) or use them only to look at
pages. Never give previews the production `RW_PROXY_SECRET` if untrusted branches can deploy.

## Changing a custom domain

Set it in Vercel, then `WEB_BASE_URL` on the backend to the new address and restart the api
(`docker compose ... up -d api`): it updates the storage CORS rule and the emailed links.

## Operations

Health, metrics, backups, updates and debugging are the same as for the single-host stack: `deploy.md`,
`backup-restore.md`, `debugging.md`. Update the backend with `git pull` and the same `up -d --build`; Vercel deploys
the web app on every push to the production branch.
