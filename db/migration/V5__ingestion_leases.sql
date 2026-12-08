-- U10: the ingestion reaper finds RUNNING jobs whose lease expired (blueprint Ch.22.1, Ch.19.7).
CREATE INDEX ix_ingest_lease ON ingestion_jobs(lease_expires_at) WHERE status = 'RUNNING';
