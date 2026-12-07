# Spec index

Source of truth: `docs/architecture/blueprint-v1.0.pdf` ("Multi-Agent AI Research Workspace: Complete System
Architecture and Technical Implementation Blueprint", v1.0, 4 Dec 2026).

**Page numbers.** "p." is the printed page number. PDF page = printed page + 5 (printed p.1 is PDF page 6).
Read with e.g. the Read tool `pages: "58-62"` for printed pp.53–57.

## Chapter map

| Ch | Title | p. | Ch | Title | p. |
|---|---|---|---|---|---|
| 1 | Executive summary | 1 | 19 | Java–Python communication | 78 |
| 2 | Product vision | 3 | 20 | REST API specification | 82 |
| 3 | Functional requirements, assumptions, open decisions O-1..O-7 | 4 | 21 | Frontend architecture | 95 |
| 4 | Non-functional requirements | 6 | 22 | Document processing pipeline | 98 |
| 5 | Finalized decisions, ADR-001..012 | 7 | 23 | RAG architecture | 101 |
| 6 | High-level architecture, 7 layers | 11 | 24 | Evidence and citation tracking | 104 |
| 7 | Component architecture, module table | 14 | 25 | Security architecture | 107 |
| 8 | Intent Analyzer, Context Manager | 16 | 26 | Reliability and observability | 109 |
| 9 | Agent Registry | 19 | 27 | End-to-end workflows A–G | 111 |
| 10 | Recommendation engine (score-v1) | 22 | 28 | Repository structure | 121 |
| 11 | Execution engine (Python + Java) | 26 | 29 | Testing and evaluation | 123 |
| 12 | Nine specialised agents | 35 | 30 | Deployment | 127 |
| 13 | Agent lifecycle, state machine | 40 | 31 | Roadmap | 129 |
| 14 | Agent communication, handoffs | 43 | 32 | MVP scope | 135 |
| 15 | Project Knowledge Hub | 45 | 33 | Future enhancements | 136 |
| 16 | Tool Registry and gateway | 49 | 34 | Risks | 137 |
| 17 | Database design + data dictionary | 53 | 35 | Final recommendations | 138 |
| 18 | Technology stack | 73 | | | |

Appendices: A Mermaid sources p.139 · B PostgreSQL schema p.146 (isolation test p.152) · C Python runtime core p.153 ·
D Java examples p.154 · E detailed schemas p.159 · F traceability p.162 · G references p.163 · H glossary p.165.

Chapter 20 sections: conventions/errors p.82 · auth p.82 · projects p.83 · agents p.85 · recommendations p.86 ·
executions p.86 · handoffs p.88 · conversations p.89 · documents p.90 · knowledge p.92 · SSE p.94.
Chapter 27 workflows: A p.111 · B p.112 · C p.113 · D p.114 · E p.116 · F p.117 · G p.119 · error codes p.120.

## Unit → what to read

| Unit | Title | Read (chapter / printed pages) |
|---|---|---|
| U00 | Environment and repository bootstrap | 18 (73–77), 28 (121–122), 30 (127–128) |
| U01 | Database and backend skeleton | 17 (53–72), App. B (146–152), 20.1–20.2 (82), 7 (14–15), App. D error/handler (156) |
| U02 | Authentication and users | 20.3 (82–83), 25 (107–108), ADR-012 (10) |
| U03 | Projects, membership, access guard, notes | 15.7 (47), 20.4 (83–85), 20.11 notes (94), 25 (107), App. D ProjectAccess (155) |
| U04 | Agent registry and tool catalog | 9 (19–21), 12 (35–39), 16.1–16.4 (49–50), 20.5 (85) |
| U05 | Python runtime foundation | 11 (26–34), 16.5–16.8 (50–52), App. C (153), 29.5 (124–125) |
| U06 | Execution backend | 13 (40–42), 19 (78–81), 20.7 + 20.12 (86–88, 94), App. D ExecutionService (154–155) |
| U07 | End-to-end worker | 11.10 (33), 13.3 (41–42), 19.7 (80), 27 C/F/G (113–120) |
| U08 | Recommendation engine | 8.1 (16–17), 10 (22–25), 20.6 (86), 27 B (112–113) |
| U09 | Documents and storage | 15.3 (46), 20.10 (90–92), 22.1 validation/storage rows (99), 25 uploads (107) |
| U10 | Ingestion pipeline | 22 (98–100), 23.2 (102), 19.4 ingestion endpoints (79–80) |
| U11 | Knowledge Hub | 15 (45–48), 23 (101–103), 24 (104–106), 20.11 (92–94), 8.2 (17–18) |
| U12 | Research Discovery agent | 12.3 (35), 16.2–16.3 (49–50), 24.4 (106) |
| U13 | Literature Review agent | 12.4 (36), 11.5 (29), 23.6 (102), App. E (159–161) |
| U14 | Research Gap agent and handoffs | 12.5 + 12.12 (36, 39), 14 (43–44), 20.8 (88–89), 27 D/E (114–117) |
| U15 | Frontend foundation | 21 (95–97), 20.1–20.4 (82–85) |
| U16 | Frontend workspace | 21.2–21.7 (95–97), 20.5–20.7, 20.12 |
| U17 | Frontend knowledge and results | 21.8 (97), 24.6 (106), 20.8–20.11 |
| U18 | Question/Hypothesis + Methodology agents | 12.6–12.7 (36–37) |
| U19 | Dataset Discovery + Statistical Analysis | 12.8–12.9 (37–38), 16.2 (49) |
| U20 | Academic Writing + Critical Reviewer | 12.10–12.11 (38–39), 24 (104–106) |
| U21 | Hardening and production readiness | 25 (107–108), 26 (109–110), 29 (123–126), 30 (127–128), 34 (137) |

## Repository layout (user-chosen; deviates from blueprint `apps/*`)

| Blueprint path | This repo |
|---|---|
| `apps/web` | `frontend/` |
| `apps/api` | `backend/api/` |
| `apps/agent-runtime` | `backend/agent-runtime/` |
| everything else (`contracts/`, `db/migration/`, `infra/`, `evals/`, `docs/`, `scripts/`) | unchanged |
