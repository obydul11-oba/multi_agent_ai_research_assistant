# Risk register and security test map

Blueprint Ch.34 (risks R1–R15) and Ch.25.2 (threats), mapped to what this repository implements and where it is
tested. Status reflects U21 (2026-12-08). "Open" items need an owner before launch.

Review against the OWASP ASVS and the OWASP Top 10 for LLM Applications (2026) before launch (Ch.25.2); the
prompt-injection cases below cite the LLM Top 10 ids they exercise.

## Architectural risks (Ch.34)

| # | Risk | Controls in the code | Tests and checks | Early warning to watch | Status |
|---|---|---|---|---|---|
| R1 | Plausible but wrong claims reach a paper | Evidence gate (quote must be in the cited passage, else UNVERIFIED); evidence judge; claim labels; findings enter the knowledge base only after user approval; writing cites only platform keys, uncited facts get `[needs source]` | `test_engine.py::test_fabricated_quote_is_downgraded`, `test_knowledge.py` (judge), `test_writing_agents.py`, red-team RT-03, RT-06 | Rising rejection rate of proposed findings | Mitigated; RT-08 records the limit (a false sentence planted in a source is quoted faithfully) |
| R2 | Users approve findings without reading | Quote and location shown inline in the review queue; bulk approval only for SUPPORTED findings whose evidence was all judged supporting (`BULK_NOT_ALLOWED`) | `Knowledge.test.tsx`, `KnowledgeIntegrationTest` (bulk rules) | Very fast approvals (audit log `finding.approved` timestamps) | Mitigated; no alert on approval speed yet (open) |
| R3 | Prompt injection through documents | Structural limits: tool allow-list ∧ grant, per-tool budgets, `<untrusted_data>` with `<` escaped, project scope from the grant, approval before anything is stored, no model-supplied URLs fetched | `evals/redteam/prompt-injection.json` via `tests/test_redteam.py` (RT-01–RT-08), `test_engine.py` (DENIED tools) | Odd tool queries; DENIED spikes in `tool_execution_logs` | Mitigated; grow the set with every report |
| R4 | LLM cost overruns | Token budget per run, daily cost cap per user, per-user recommendation and execution limits, fast alias for cheap steps, embedding cache | `ExecutionIntegrationTest` (cap, quotas), `scripts/load-test.py` abuse checks | Cost per run trend (`llm_usage`) | Mitigated |
| R5 | Provider model change degrades quality | Model per alias in configuration, manifests versioned and hashed, per-agent gold sets and scorers, recommendation runner with Ch.29 targets | `evals/agents/*`, `scripts/eval-recommendations.py`, `test_catalog.py` | Metric drift between evaluation runs | Partly: gold sets are samples; build real ones before launch (open) |
| R6 | Academic API pricing, limits or terms change | Provider adapters behind one interface, caching, daily OpenAlex allowance, two in-call retries with jitter, per-provider circuit breakers | `test_discovery.py`, `test_hardening.py` (retries, breakers) | 429 rate per provider, open circuits in logs | Mitigated |
| R7 | Poor PDF extraction corrupts evidence | Docling primary, pypdf fallback, per-page quality report (PARTIAL), page viewer, quote location checks | `test_ingestion_*.py`, `IngestionIntegrationTest` | Quote location failures | Partly: the parse benchmark on real papers is still to be run (open) |
| R8 | Filtered vector search misses passages | Exact search for small projects, hybrid lexical + vector, recall benchmark | `test_knowledge.py::test_benchmark_scores_recall_and_ndcg_on_labelled_pairs`, `KnowledgeIntegrationTest` | Recall below target | Partly: benchmark run only with the fake embedder (Known issues) |
| R9 | Cross-project leakage | Access guard, project-scoped queries, composite foreign keys, project-prefixed object keys, grant tokens | `ProjectIsolationIntegrationTest` (two tenants over every route), `KnowledgeIntegrationTest` | Any isolation test failure | Mitigated |
| R10 | Two-language contract drift | `contracts/` (OpenAPI, agent schemas, intent rules) with checks on both sides | `OpenApiContractTest`, `npm run api:check`, `test_catalog.py`, `IntentRulesTest` + `test_intent.py` on the same 153 requests, CI "contracts are current" | Schema errors at publish or start | Mitigated |
| R11 | LangGraph breaking changes | Pinned `<1.3`; only the orchestrator imports it (import-linter contract) | `lint-imports`, `test_checkpoint_postgres.py` | Upgrade test failures | Mitigated |
| R12 | Scope too large for the team | Units U00–U21 with acceptance per unit (PROGRESS.md) | — | Slipping acceptance | Process |
| R13 | Copyright or data protection complaint | Users upload their own material; discovery stores metadata and links, fetches only open-access records; short quotes; export and deletion; 30-day purge | `ProjectPurgeIntegrationTest`, discovery tests | Takedown request | Mitigated; legal review before launch (open) |
| R14 | Gap analysis taken as proof of novelty | Platform-bounded coverage statement, SPECULATIVE label, counter-evidence search | `test_research_gap.py::test_coverage_is_bounded_by_the_platform_and_gaps_become_claims` | User feedback | Mitigated |
| R15 | Ghost-writing against institutional rules | Evidence-bound writing, fixed disclosure on every writing result, provenance (citation map, references) | `test_writing_agents.py`, writing journey in Playwright | Usage patterns (writing runs per user) | Mitigated; no usage alert yet (open) |

## Threats and controls (Ch.25.2)

| Threat | Control | Test |
|---|---|---|
| IDOR across projects | Guard and composite keys; 404 | `ProjectIsolationIntegrationTest` (every route, two tenants) |
| Malicious PDF exploiting a parser | Sandboxed process (CPU, memory, time limits, no credentials), magic bytes, size limits, optional ClamAV, empty network namespace where allowed, ingestion worker on an internal-only network in production (D101) | `test_ingestion_worker.py` (rejects), `test_hardening.py` (isolation modes). A fuzz corpus is still open |
| Injection via document text | Capability limits, evidence gate, approval | Red-team set (`tests/test_redteam.py`) |
| Cost exhaustion | Budgets, quotas, caps, rate limits | `ExecutionIntegrationTest`, `scripts/load-test.py` (429, never 5xx) |
| Stolen session | HttpOnly Secure SameSite cookie, server-side session, rotation at login, 12 h idle / 7 d absolute, revocation on disable and on password reset | `AuthIntegrationTest`, `AccountEmailIntegrationTest` |
| SSRF | No user- or model-supplied URL is fetched; providers are fixed hosts | Code review; tool inputs carry queries and DOIs only |
| Stored XSS (titles, model output) | React escaping, no raw HTML rendering, CSP from the proxy, API `default-src 'none'` | Web unit tests render payloads as text; `smoke-hardening.py` headers |
| Supply chain compromise | Lock files (Maven BOM, `uv.lock`, `package-lock.json`), Dependabot, `npm audit`, Trivy image scan, gitleaks | `.github/workflows/ci.yml`, `.github/dependabot.yml`. Image signing is open |
| Compromised worker | Grant tokens scoped to the claimed attempt, no business database access, internal-only network for ingestion | `GrantTokensTest`, `InternalJwtDecoderTest`, `test_checkpoint_postgres.py` (runtime role cannot read business tables) |
