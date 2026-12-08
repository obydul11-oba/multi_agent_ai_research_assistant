package ai.researchworkspace.execution.service;

import ai.researchworkspace.execution.domain.ExecutionEvent;
import ai.researchworkspace.execution.domain.ExecutionUsage;
import ai.researchworkspace.execution.repository.ExecutionRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The execution monitor's timeline and cost (blueprint Ch.21.2 #10). The SSE stream gives the same events live; this
 * read gives them at once for runs that finished, without opening a stream slot.
 */
@Service
public class ExecutionTimelineService {
    /** More events than any run writes today; the stream is the way to follow longer runs. */
    public static final int MAX_EVENTS = 1000;

    public record Timeline(List<ExecutionEvent> events, boolean truncated, ExecutionUsage usage) {}

    private final ExecutionService executions;
    private final ExecutionEvents events;
    private final ExecutionRepository repository;

    public ExecutionTimelineService(ExecutionService executions, ExecutionEvents events,
                                    ExecutionRepository repository) {
        this.executions = executions;
        this.events = events;
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Timeline timeline(UUID userId, UUID executionId) {
        executions.requireVisible(userId, executionId);   // 404 for outsiders
        List<ExecutionEvent> rows = events.after(executionId, 0, MAX_EVENTS + 1);
        boolean truncated = rows.size() > MAX_EVENTS;
        return new Timeline(truncated ? rows.subList(0, MAX_EVENTS) : rows, truncated,
                repository.usage(executionId));
    }
}
