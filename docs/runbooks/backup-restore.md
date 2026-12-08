# Backup and restore (blueprint Ch.30.5)

What must survive: PostgreSQL (the business record) and object storage (the files). Redis holds sessions, rate
limit counters and the command streams; its persistence (AOF) is a convenience only: losing it signs everyone out
and the Core's reconciler re-queues work from PostgreSQL (outbox, leases). Checkpoints (schema `agent_rt`) are
disposable execution state.

## PostgreSQL: continuous archiving with point-in-time recovery

Production: a managed PostgreSQL with PITR, or WAL archiving with a tool such as pgBackRest or WAL-G to a
versioned bucket in another account. Targets (assumption A114): RPO ≤ 5 minutes, RTO ≤ 4 hours, base backups
daily, retention 35 days (longer than the 30-day project recovery window).

Minimal self-hosted setup on the Compose stack (logical dump, RPO = dump interval):

```bash
# Nightly, from the host (writes a compressed custom-format dump):
docker compose --env-file .env.production -f infra/compose.prod.yaml exec -T postgres \
  sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > backups/rw-$(date +%F).dump
```

## Object storage

Enable bucket versioning on the production object store and replicate to a second region or account. On the
single-host SeaweedFS, back up the `storage` volume (or run `weed filer.backup` to another store). Objects are
immutable per version (`projects/{project}/documents/{document}/v{n}.pdf`), so an incremental copy is enough.

## Restore order

1. **Database** to the chosen point in time (`pg_restore -d "$POSTGRES_DB" --clean --if-exists backups/rw-….dump`
   into an empty database, or the provider's PITR).
2. **Objects** to the same point (bucket versions as of that time). Objects newer than the database are harmless
   (the purge and sweeper passes remove orphans); rows whose object is missing show as failed documents.
3. **Start the api**: Flyway checks the schema; the reconciler and reaper (`ExecutionMaintenance`,
   `IngestionService.reapOnce`) re-queue or close executions and ingestion jobs whose leases ran out, and the outbox
   relay re-publishes pending commands to the new Redis.
4. Start the runtime and workers. Runs that were mid-flight continue from their checkpoint if it survived, else
   restart from the beginning (at-least-once, Ch.19.7).
5. Check: `scripts/smoke-prod-stack.py`, counts of users, projects and READY documents against the last known
   values, and a document download.

## Restore test (quarterly)

Restore the latest backup into a separate environment with the steps above, run the smoke test, open three
random documents and one completed execution, and record the date, backup age, duration and issues here:

| Date | Backup point | Duration | Result | Issues |
|---|---|---|---|---|
| | | | | |
