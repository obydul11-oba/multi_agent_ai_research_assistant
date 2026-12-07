package ai.researchworkspace.execution.service;

import ai.researchworkspace.execution.domain.ExecutionEvent;
import ai.researchworkspace.execution.repository.ExecutionEventRepository;
import ai.researchworkspace.execution.repository.ExecutionRedis;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The execution event log (blueprint Ch.20.12): rows in {@code execution_events}, then a Redis notification after
 * the transaction commits so that the instance holding an SSE stream reads them. A notification is only a hint;
 * PostgreSQL is the source of truth and SSE replays from it.
 */
@Service
public class ExecutionEvents {
    private static final String PENDING = ExecutionEvents.class.getName() + ".pending";

    private final ExecutionEventRepository events;
    private final ExecutionRedis redis;

    public ExecutionEvents(ExecutionEventRepository events, ExecutionRedis redis) {
        this.events = events;
        this.redis = redis;
    }

    /** Appends an event; the caller must hold the execution's row lock. */
    public int append(UUID executionId, String type, Map<String, Object> payload) {
        int seq = events.append(executionId, type, payload);
        notifyAfterCommit(executionId);
        return seq;
    }

    public List<ExecutionEvent> after(UUID executionId, int afterSeq, int limit) {
        return events.after(executionId, afterSeq, limit);
    }

    /** Called (on a Redis listener thread) with the id of an execution that has new events. */
    public void onNotification(Consumer<UUID> listener) {
        redis.onEvents(listener);
    }

    @SuppressWarnings("unchecked")
    private void notifyAfterCommit(UUID executionId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            redis.notifyEvents(executionId);
            return;
        }
        Set<UUID> pending = (Set<UUID>) TransactionSynchronizationManager.getResource(PENDING);
        if (pending == null) {
            Set<UUID> ids = new LinkedHashSet<>();
            TransactionSynchronizationManager.bindResource(PENDING, ids);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(PENDING);
                    if (status == STATUS_COMMITTED) {
                        ids.forEach(id -> {
                            try {
                                redis.notifyEvents(id);
                            } catch (RuntimeException ignored) {
                                // SSE falls back to its periodic poll
                            }
                        });
                    }
                }
            });
            pending = ids;
        }
        pending.add(executionId);
    }
}
