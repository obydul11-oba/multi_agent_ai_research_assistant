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
| `API_URL` | No (default http://localhost:8080) | U04 | Target of `scripts/publish-catalog.sh`. |
| `S3_ENDPOINT`, `S3_REGION`, `S3_BUCKET`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `S3_PORT` | Yes (any local value) | U00 | Choose locally; SeaweedFS is configured from these at start. |
| `LLM_PROVIDER` | Yes | U05 | `fake` (default, free, deterministic), `anthropic`, or `openai_compatible`. |
| `LLM_MODEL_FAST`, `LLM_MODEL_REASONING` | Only for a real provider | U05 | Model ids behind the blueprint's `fast` / `reasoning` aliases. |
| `ANTHROPIC_API_KEY` | Only if `LLM_PROVIDER=anthropic` | U05 | Anthropic Console → API keys. Billed per token, separately from a Claude subscription. |
| `LLM_BASE_URL`, `LLM_API_KEY` | Only if `LLM_PROVIDER=openai_compatible` | U05 | Any OpenAI-compatible endpoint, e.g. a local Ollama at `http://localhost:11434/v1` (key can be blank). |
| `EMBEDDING_PROVIDER`, `EMBEDDING_MODEL` | Yes | U10 | `bge-m3` (local, about 2.3 GB download, no key) or `fake` (hash-based, tests only). |
| `OPENALEX_API_KEY` | Recommended | U12 | Free key from openalex.org (account settings). Without it, OpenAlex use is limited. |
| `CROSSREF_MAILTO` | Recommended | U12 | Your contact email; puts requests in Crossref's "polite" pool. No signup. |
| `SEMANTIC_SCHOLAR_API_KEY` | Optional | U12 | Request at semanticscholar.org/product/api. The adapter is off when blank. |

Later units add service-to-service secrets (internal JWT signing keys, session secrets); they will be listed here
when introduced.
