-- V3: schema and least-privilege role for LangGraph checkpoints (blueprint Ch.6.1, Ch.7.3 rule 4, Ch.17.6).
-- The Python runtime connects as this role, which owns schema agent_rt and nothing else: it cannot read or write
-- any business table. The runtime creates its own checkpoint tables there (AsyncPostgresSaver.setup()).
-- Role name and password come from Flyway placeholders (spring.flyway.placeholders.*), never from this file.
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${runtimeDbUser}') THEN
    EXECUTE format('CREATE ROLE %I LOGIN PASSWORD %L NOSUPERUSER NOCREATEDB NOCREATEROLE',
                   '${runtimeDbUser}', '${runtimeDbPassword}');
  END IF;
END $$;

CREATE SCHEMA IF NOT EXISTS agent_rt AUTHORIZATION "${runtimeDbUser}";
ALTER ROLE "${runtimeDbUser}" SET search_path = agent_rt;
-- No CREATE in public for this role (PostgreSQL 15+ already denies it to PUBLIC; stated here for clarity).
REVOKE CREATE ON SCHEMA public FROM "${runtimeDbUser}";
