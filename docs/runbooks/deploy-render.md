# Deploy: web app on Vercel, backend on Render (D103)

```
browser ──► Vercel (pages; /api/* rewritten) ──► rw-api (Render web service) ──► rw-postgres, rw-keyvalue
   │                                                  │  private network          rw-runtime (private service)
   │                                                  └──────────────────────────► rw-agent-worker, rw-ingestion-worker
   └──── presigned upload/download ──► Cloudflare R2 bucket (S3 API)
```

`render.yaml` (repository root) is a Render Blueprint: one click creates the API, the runtime, both workers,
PostgreSQL 18 with pgvector and a Valkey key-value store, all in one region on Render's private network. Render has
no object storage, so files go to an S3-compatible bucket; these steps use Cloudflare R2 (free up to 10 GB, no
download fees). AWS S3 works the same way with its endpoint and keys.

Rehearsed locally on 2026-12-09 with `infra/render-sim.yaml` (the same images and the environment Render gives
them, Valkey 8, the plans' memory limits) behind a production build of the web app with the Vercel variables:
`smoke-prod-stack.py` 25/25.

## Monthly cost (Render prices, December 2026)

| Resource | Plan | Price |
|---|---|---|
| rw-api | `1c-2g` (the API needs about 550 MB; there is no 1 GB size) | $25 |
| rw-runtime | `0.5c-512mb` | $7 |
| rw-agent-worker | `0.5c-512mb` | $7 |
| rw-ingestion-worker | `0.5c-512mb` | $7 |
| rw-postgres | `0.1c-256mb` (`0.5c-1g`, $19, for heavier use) | $6 |
| rw-keyvalue | `256mb`, persistence on | $10 |
| **Total** | plus the model's tokens when `LLM_PROVIDER=anthropic` | **about $62** |

Free plans do not work here: workers and private services have none, and the free key-value store keeps nothing
across restarts (sessions and queued work would be lost). Vercel's Hobby plan is enough for the web app.

## 0. Before you start

- The repository on GitHub with `render.yaml` at its root (Render reads the Blueprint from there).
- Pick the Vercel project name now: the web address will be `https://<name>.vercel.app`, and Render needs it.
- An SMTP account for account emails (any provider: Brevo, Mailgun, Postmark, Amazon SES, ...). Production requires
  email confirmation.
- Region: `render.yaml` uses `singapore` for every resource (closest to South Asia). Change all six `region:`
  lines before the first deploy if you want another; it cannot be changed later.

## 1. Storage: Cloudflare R2

1. Cloudflare dashboard → R2 → Create bucket, e.g. `research-workspace` (location: Asia-Pacific).
2. Bucket → Settings → CORS policy → add (use your Vercel address):
   ```json
   [
     {
       "AllowedOrigins": ["https://<name>.vercel.app"],
       "AllowedMethods": ["GET", "PUT", "HEAD"],
       "AllowedHeaders": ["content-type", "content-length"],
       "ExposeHeaders": ["ETag"],
       "MaxAgeSeconds": 600
     }
   ]
   ```
3. R2 → Manage API tokens → Create API token: permission **Object Read & Write**, limited to this bucket. Note the
   **Access Key ID**, **Secret Access Key** and the endpoint `https://<account-id>.r2.cloudflarestorage.com`.

## 2. Service keys

```bash
scripts/render-keys.sh        # new ES256 keys in .secrets/render/ (git-ignored); prints where each one goes
```

## 3. Render

1. Render dashboard → New → **Blueprint** → connect the GitHub repository → it reads `render.yaml`.
2. Fill in the values it asks for (`sync: false`):

   | Variable | Service | Value |
   |---|---|---|
   | `WEB_BASE_URL` | rw-api | `https://<name>.vercel.app` |
   | `S3_ENDPOINT`, `S3_PUBLIC_ENDPOINT` | rw-api | `https://<account-id>.r2.cloudflarestorage.com` (both) |
   | `S3_BUCKET`, `S3_ACCESS_KEY`, `S3_SECRET_KEY` | rw-api | from step 1 |
   | `RW_CORE_API_PRIVATE_KEY`, `RW_CORE_API_PUBLIC_KEY`, `RW_AGENT_RUNTIME_PUBLIC_KEY`, `RW_CI_PUBLISHER_PUBLIC_KEY` | rw-api | key files, as `render-keys.sh` printed |
   | `AGENT_RUNTIME_PRIVATE_KEY`, `CORE_API_PUBLIC_KEY` | rw-runtime, rw-agent-worker, rw-ingestion-worker | key files, as printed |
   | `MAIL_FROM`, `SMTP_HOST`, `SMTP_USERNAME`, `SMTP_PASSWORD` | rw-api | your mail provider (`MAIL_FROM` like `Research Workspace <no-reply@yourdomain>`) |

   Paste PEM keys whole, including the `-----BEGIN ...-----` and `-----END ...-----` lines.
3. Apply. The first build takes 10-20 minutes (Java and Python images). The API runs the database migrations on start.
4. Check: open `https://<rw-api address>/readyz` (the address is on the rw-api page, e.g.
   `https://rw-api.onrender.com` or with a suffix) → `{"status":"UP"}`.
5. Publish the agent catalog from your computer (signed with the ci-publisher key; the API accepts it from
   anywhere because it checks the signature):
   ```bash
   API_URL=https://<rw-api address> scripts/publish-catalog.sh --activate --key "$PWD/.secrets/render/ci-publisher.key.pem"
   ```
6. Copy the generated `RW_PROXY_SHARED_SECRET` from rw-api → Environment (needed for Vercel).

## 4. Vercel

1. Vercel → Add New → Project → import the repository, **Root Directory `frontend`**, project name `<name>`.
2. Environment Variables:

   | Name | Value |
   |---|---|
   | `API_ORIGIN` | `https://<rw-api address>` |
   | `RW_PROXY_SECRET` | the `RW_PROXY_SHARED_SECRET` from Render (mark Sensitive) |
   | `S3_PUBLIC_ORIGIN` | `https://<account-id>.r2.cloudflarestorage.com` |

3. Settings → Functions → Region: **Singapore (sin1)**, next to the backend (every `/api` call passes through it).
4. Deploy, then open the site: create an account, open the emailed link, sign in, upload a PDF, run an agent.

## Real AI model and live sources

In Render → Environment Groups → `rw-runtime`: set `LLM_PROVIDER=anthropic` and add `ANTHROPIC_API_KEY` (in the
dashboard only; never in `render.yaml`). Optionally `SCHOLARLY_PROVIDER=live`, `DATASET_PROVIDER=live`. The runtime
and both workers restart with the new values. The per-user daily cost cap (`RW_DAILY_COST_CAP_MICRO_USD`, $5) is set
on rw-api.

## Differences from the Docker-host layouts

- **No network isolation for PDF parsing.** Render services cannot be denied internet access, so the ingestion
  worker's only barrier is the parse sandbox (D101 not met). Use `compose.prod.yaml` or `compose.vercel.yaml` on
  your own host if that matters.
- **`/internal` is reachable from the internet** on the API's address, protected by its ES256 service tokens (as
  inside the private network). Nothing else changes: `/actuator` stays on the private management port, the API
  description is off.
- **Health check**: Render calls `/readyz` (database and Valkey reachable); `/livez` answers while the process runs.
- **Backups**: check what your Render Postgres plan includes (Render's Postgres backup and recovery docs) and test a
  restore as in `backup-restore.md`. R2 keeps one copy of each file: add a copy job if you need a second one.

## Updating

Render deploys every push to the connected branch (all four services rebuild). Vercel deploys the web app on every
push. Database migrations run when the new API starts; keep them expand-only (`deploy.md`).
