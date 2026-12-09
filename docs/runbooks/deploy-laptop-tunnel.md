# Deploy: web app on Vercel, backend on your laptop (Cloudflare quick tunnel, D104)

Free, no card: Vercel's Hobby plan serves the pages; the whole backend runs in Docker on this laptop
(`infra/compose.prod.yaml` + `infra/compose.laptop.yaml`); a Cloudflare quick tunnel gives it a public HTTPS address
without an account, a domain or router settings.

```
browser ──► Vercel (pages; /api/* rewritten) ──► https://<random>.trycloudflare.com ──► laptop: Caddy ──► api, storage
   └──── presigned upload/download ─────────────► https://<random>.trycloudflare.com/<bucket>/...
```

Limits:
- The site works only while the laptop is on, online and the stack is running.
- The tunnel address is random and changes whenever the tunnel restarts (laptop or Docker restart, `--new-url`).
  Vercel then needs the new address and a redeploy (about 1-2 minutes; automatic, see "Automatic Vercel update").
- Quick tunnels do not pass server-sent events and allow 200 requests in flight. Run pages re-read an active run every
  4 seconds, so progress still appears, a few seconds late. Cloudflare calls quick tunnels "for testing and
  development" with no uptime guarantee: fine for a demo, not for real users.

## Start

Needs Docker. Everything else is in the repository.

```bash
scripts/laptop-backend.sh up        # first time: creates .env.laptop; set WEB_BASE_URL to your Vercel address, rerun
```

It creates missing secrets (`.secrets/prod/`), starts the tunnel, builds and starts the backend, publishes the agent
catalog, checks the public address and prints it:

```
Public address : https://<random>.trycloudflare.com   (API_ORIGIN and S3_PUBLIC_ORIGIN in Vercel)
```

`scripts/laptop-backend.sh status` shows the containers and the address; `down` stops everything (data is kept in
Docker volumes of the project `rwlaptop`).

## Vercel settings

Project → Settings → General: **Root Directory `frontend`**. Settings → Environment Variables, environment
Production:

| Name | Value |
|---|---|
| `API_ORIGIN` | the public address |
| `S3_PUBLIC_ORIGIN` | the same address |
| `RW_PROXY_SECRET` | the content of `.secrets/prod/proxy_shared_secret` (mark it Sensitive; set once) |

Then Deployments → the latest deployment → ⋯ → Redeploy. Variables apply only to new deployments.

### Automatic Vercel update (optional)

So that `up` updates the two addresses and redeploys by itself when the address changes:
1. Vercel → Account Settings → Tokens: create a token; save it in `.secrets/laptop/vercel_token`.
2. Project → Settings → Git → Deploy Hooks: create one for the branch `main`; save its URL in
   `.secrets/laptop/vercel_deploy_hook`.
3. In `.env.laptop`: `VERCEL_PROJECT=<project name>` (and `VERCEL_TEAM_ID` if the project belongs to a team).

Both files are secrets (anyone with them can change or redeploy the project); `.secrets/` is ignored by Git.

## Email and accounts

By default emails go to Mailpit on the laptop (http://127.0.0.1:8026) and sign-up needs no confirmation
(`RW_REQUIRE_EMAIL_VERIFICATION=false`), so visitors can register. For real email, e.g. Gmail with an app password:
in `.env.laptop` set `SMTP_HOST=smtp.gmail.com`, `SMTP_PORT=587`, `SMTP_STARTTLS=true`, `SMTP_USERNAME=<address>`,
`MAIL_FROM=<address>`, `RW_REQUIRE_EMAIL_VERIFICATION=true`; the app password in `.secrets/prod/smtp_password`;
then `scripts/laptop-backend.sh up`.

## Real model

`LLM_PROVIDER=anthropic` in `.env.laptop`, the key in `.secrets/prod/anthropic_api_key`, then `up` (docs/KEYS.md).

## Check

```bash
(cd backend/agent-runtime && SMOKE_ENV_FILE=../../.env.laptop \
  SMOKE_COMPOSE_FILES=infra/compose.prod.yaml:infra/compose.laptop.yaml SMOKE_MAILPIT=http://127.0.0.1:8026 \
  SMOKE_FORWARDED_IP_CHECK=1 uv run python ../../scripts/smoke-prod-stack.py https://<your Vercel address>)
```
With verification off, the two "verification required" checks fail by design.

## Same as the Docker-host layout

Networks and egress isolation (D101: the PDF parser has no internet), secrets as files, `/internal` and `/actuator`
not reachable from outside, per-visitor rate limits (D102). Backups: `backup-restore.md` with the project `rwlaptop`.
