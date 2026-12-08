# Debugging a failed execution (blueprint Ch.26.4)

Every API response carries `X-Trace-Id`. The same id is stored in `audit_log.trace_id`, travels in the command's
`traceparent` (outbox payload) and appears on every runtime log line of the run (`traceId`, `executionId`,
`attemptNo`, `projectId`; JSON with `LOG_FORMAT=json`). Logs never contain document text or prompts.

1. **Open the execution**: status, error class, code, message and attempts.
   ```sql
   SELECT e.status, e.error_code, e.error_message, a.attempt_no, a.status AS attempt_status,
          a.error_class, a.error_detail, a.started_at, a.finished_at
   FROM agent_executions e JOIN execution_attempts a ON a.execution_id = e.id
   WHERE e.id = :execution_id ORDER BY a.attempt_no;
   ```
2. **Follow the trace**: take the trace id from the user's report (`X-Trace-Id`) or from the outbox
   (`SELECT payload->>'traceparent' FROM outbox_events WHERE aggregate_id = :execution_id`), then filter the logs:
   `docker compose … logs api agent-worker | grep <traceId>` (or the log store's `traceId` field). The timing of
   claim, retrieval, model and tool calls is in the worker lines.
3. **Last completed stage**: `SELECT seq, event_type, payload, created_at FROM execution_events WHERE execution_id = :id
   ORDER BY seq DESC LIMIT 20;`
4. **Tools**: `SELECT tool_id, outcome, latency_ms, created_at FROM tool_execution_logs WHERE execution_id = :id;`
   Look for DENIED (permission or budget), TIMEOUT, INVALID_INPUT. "unavailable after repeated failures" in the
   worker log means a provider's circuit breaker is open (Ch.26.2); it closes after `BREAKER_RESET_S`.
5. **Model usage**: `SELECT model, input_tokens, output_tokens, latency_ms, purpose FROM llm_usage WHERE
   execution_id = :id;` for token exhaustion (`TOKEN_BUDGET_EXCEEDED`) or unusual latency.
6. **Context**: `SELECT context_manifest FROM agent_executions WHERE id = :id;` Were the right documents included, was anything omitted?
7. **Checkpoint** (with the user's consent and an audited break-glass role only): `agent_rt.checkpoints` for
   `thread_id = :execution_id`. Checkpoints are deleted 37 days after their last write (D98).
8. **Reproduce** in development from the stored agent version and input with `LLM_PROVIDER=fake` or a scripted
   model (`tests/scripted.py`), using recorded tool responses.
9. **Add the case** to the agent's regression set (`evals/agents/<agent>/`), or to `evals/redteam/` for an
   injection.

## Other recurring checks

| Symptom | Where to look |
|---|---|
| A worker is not taking work | `python -m agent_runtime.healthcheck worker` inside the container; `XINFO GROUPS rw:agent-commands`; dead letters in `rw:agent-commands:dead` |
| Readiness DOWN | `:8081/actuator/health/readiness` with an admin session shows which of database or Redis; liveness stays UP on purpose |
| Many 429 from one address in development | All browsers share the dev server's address (A87). Clear: `docker exec rw-redis-1 redis-cli DEL rw:rl:auth:register:ip:127.0.0.1 rw:rl:auth:login:ip:127.0.0.1` |
| Behind a proxy every user shares one limit | `FORWARD_HEADERS_STRATEGY=native` (prod profile) and the proxy on a private address |
| No verification email | `MAIL_PROVIDER` and the api log (`account email … could not be sent`); Mailpit UI locally |
