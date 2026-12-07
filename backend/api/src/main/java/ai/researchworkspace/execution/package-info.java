/**
 * Execution lifecycle: start, claim, heartbeat, complete, cancel, SSE, outputs, handoffs, outbox. Owns: agent_executions, execution_attempts, execution_events, execution_outputs, handoff_requests, outbox_events, llm_usage. (Ch.11, Ch.13)
 *
 * <p>Layers: {@code web} (presentation) -&gt; {@code service} (business) -&gt; {@code repository} (data);
 * {@code domain} holds types shared by all three.
 */
package ai.researchworkspace.execution;
