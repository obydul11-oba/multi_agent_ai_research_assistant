# Multi-Agent AI Research Workspace

A web application for researchers. You create a project, upload papers and data, describe what you want to do, and
the app recommends which of its nine specialised AI agents fits the task. Each agent runs only after you approve it,
and every claim it makes is labelled and linked to the exact passage in your documents that supports it.

The whole project runs on your own computer. You do not need a cloud account, a paid server or an AI API key: without
a key, a built-in test model gives placeholder answers so you can try every screen for free (see Step 4).

## What you need

| Tool | Version | Check with | Download |
|---|---|---|---|
| Git | any recent | `git --version` | https://git-scm.com/downloads |
| Docker | Docker Desktop (Windows, macOS) or Docker Engine with Compose (Linux) | `docker compose version` | https://docs.docker.com/get-docker/ |

That is all. Java, Python, Node.js and the databases run inside Docker.

- Give Docker at least **4 GB of memory** (Docker Desktop → Settings → Resources) and keep about **15 GB of disk** free.
- **Windows:** run the commands below in **Git Bash** (installed with Git) or in WSL, not in PowerShell or Command
  Prompt: the start script is a bash script. Start Docker Desktop before you begin.

## Step 1: Download the project

```bash
git clone https://github.com/obydul11-oba/multi_agent_ai_research_assistant.git
cd multi_agent_ai_research_assistant
```

No Git? On the GitHub page click **Code → Download ZIP**, unzip it and open a terminal (Git Bash on Windows) in the
unzipped folder.

## Step 2: Start the app

```bash
scripts/docker-local.sh up
```

The first start builds everything and takes several minutes (it downloads a few GB). Later starts take about a
minute. When it finishes you see:

```
The app is running.
  Open the app : http://localhost:8088
  Emails       : http://localhost:8025   (Mailpit: the account confirmation link arrives here)
```

The script creates its settings file (`.env.production`) and random passwords (`.secrets/prod/`) on the first run.
Both stay on your computer and are never committed to Git.

## Step 3: Create an account and try it

1. Open **http://localhost:8088** and sign up.
2. Open **http://localhost:8025**. This is Mailpit, a local inbox that catches the app's emails; nothing is really
   sent. Open the confirmation email and click the link.
3. Sign in, create a project and upload a PDF paper on its **Documents** page.
4. Go to **Ask**, describe what you want in plain words and start one of the recommended agents.

## Step 4 (optional): Connect a real AI model

Without a key the app uses a built-in test model: every screen works, agents finish their runs and the results show
how the app works, but the answers are placeholders. For real analysis with Claude:

1. Create an API key in the Claude Console: https://console.anthropic.com/ (billed per use, separately from a Claude
   subscription).
2. Put the key, and nothing else, in the file `.secrets/prod/anthropic_api_key`.
3. In `.env.production` change `LLM_PROVIDER=fake` to `LLM_PROVIDER=anthropic`.
4. Run `scripts/docker-local.sh up` again.

Real paper and dataset search: set `SCHOLARLY_PROVIDER=live` (OpenAlex and Crossref) and `DATASET_PROVIDER=live`
(DataCite, Zenodo, Hugging Face) in `.env.production`. They need no key, only an internet connection. Other model
providers (any OpenAI-compatible server such as Ollama) and every other setting: [docs/KEYS.md](docs/KEYS.md).

## Running it again later

```bash
scripts/docker-local.sh up       # start
scripts/docker-local.sh status   # what is running
scripts/docker-local.sh down     # stop; your projects and documents are kept
scripts/docker-local.sh wipe     # stop and delete all data, to start fresh
```

After `git pull`, `up` rebuilds whatever changed.

## How to use it

- **Projects:** create one per research topic.
- **Documents:** upload PDF papers (text-based) and CSV data files. Papers are split into passages the agents can quote.
- **Ask:** describe your goal; the app recommends agents, explains why and suggests an order.
- **Agent workspace:** check the pre-filled form and start the run. Progress, tool calls and any question the agent
  asks you appear as it works.
- **Results:** claims are labelled **Supported**, **AI interpretation**, **Hypothesis** or **Unverified**. Click a
  quote to see the passage and page it came from. Export a result as Markdown.
- **Knowledge:** approve or reject findings and sources. Other agents only build on what you approved.

## The nine agents

| Agent | What it does |
|---|---|
| Research Discovery | Searches for papers (OpenAlex, Crossref) and adds them as candidate sources |
| Literature Review | Per-paper summaries, a comparison matrix and a synthesis with quotes |
| Research Gap Analysis | Finds gaps, marking which are backed by evidence and which are speculative |
| Research Question & Hypothesis | Sharpens questions and proposes testable hypotheses |
| Research Methodology | Recommends a study design, alternatives with trade-offs, and ethics flags |
| Dataset Discovery | Searches DataCite, Zenodo and Hugging Face; copies licences or marks them unknown |
| Statistical & Experimental Analysis | Picks a test and computes it on your CSV with a built-in statistics tool |
| Academic Writing | Drafts or revises sections, citing only your project's sources and marking what needs one |
| Critical Research Reviewer | Gives located, constructive feedback on a draft or paper and checks its citations |

## Troubleshooting

| Problem | Fix |
|---|---|
| `Docker is not running` | Start Docker Desktop (Windows, macOS) or `sudo systemctl start docker` (Linux) and run the command again |
| `permission denied` on Linux | Add yourself to the docker group: `sudo usermod -aG docker $USER`, then log out and back in |
| `bad interpreter` or `$'\r': command not found` (Windows) | The scripts got Windows line endings: run `git config --global core.autocrlf input`, delete the folder and clone again |
| `scripts/docker-local.sh: Permission denied` | Run it as `bash scripts/docker-local.sh up` |
| A port is already in use (8088, 8025 or 8333) | Stop the program using it, or change `PROXY_HTTP_PORT` / `S3_PORT` in `.env.production` |
| The build fails or a container keeps restarting | Give Docker more memory (at least 4 GB), then `scripts/docker-local.sh up` again; see the logs with `docker compose --env-file .env.production -f infra/compose.prod.yaml logs api` |
| No confirmation email | Open http://localhost:8025: emails never leave your computer |
| Agent answers are placeholders | No AI key is set; see Step 4 |
| An uploaded PDF has little or no text | It is a scanned image; text recognition (OCR) is not supported |

## For developers

Run each part from source with hot reload (needs JDK 25, Maven 3.9+, Python 3.12 with uv, Node.js 22+ and Docker),
run the tests, and see the architecture and design decisions: [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md),
[PROGRESS.md](PROGRESS.md) and the blueprint in [docs/architecture/](docs/architecture/).

Put it online: web app on Vercel with the backend on your laptop through a free Cloudflare tunnel
([guide](docs/runbooks/deploy-laptop-tunnel.md)), on a server ([guide](docs/runbooks/deploy-vercel.md)), or on
Render ([guide](docs/runbooks/deploy-render.md)).

## Project layout

```
frontend/                 Next.js website
backend/api/              Java (Spring Boot) API: accounts, projects, documents, runs, permissions
backend/agent-runtime/    Python: the nine agents, their tools, document processing
db/migration/             database schema
infra/                    Docker Compose files and Dockerfiles
scripts/                  start, test and deploy scripts
docs/                     architecture, guides (runbooks), settings (KEYS.md)
```
