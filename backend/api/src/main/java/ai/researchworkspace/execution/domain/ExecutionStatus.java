package ai.researchworkspace.execution.domain;

import java.util.Set;

/**
 * Execution state machine, exactly as blueprint Ch.13.2 defines it (compiled there). COMPLETED, FAILED and
 * CANCELLED are terminal and never change; every transition is an update guarded by the current status.
 */
public enum ExecutionStatus {
    CREATED, QUEUED, RUNNING, WAITING_FOR_USER, COMPLETED, FAILED, CANCELLED;

    public Set<ExecutionStatus> next() {
        return switch (this) {
            case CREATED -> Set.of(QUEUED, FAILED, CANCELLED);
            case QUEUED -> Set.of(RUNNING, FAILED, CANCELLED);
            case RUNNING -> Set.of(QUEUED, WAITING_FOR_USER, COMPLETED, FAILED, CANCELLED);
            case WAITING_FOR_USER -> Set.of(QUEUED, FAILED, CANCELLED);
            case COMPLETED, FAILED, CANCELLED -> Set.of();
        };
    }

    public boolean terminal() { return next().isEmpty(); }

    public boolean canMoveTo(ExecutionStatus target) { return next().contains(target); }

    /** Statuses from which {@code target} can be reached in one step. */
    public static Set<ExecutionStatus> predecessorsOf(ExecutionStatus target) {
        var out = java.util.EnumSet.noneOf(ExecutionStatus.class);
        for (ExecutionStatus s : values()) {
            if (s.canMoveTo(target)) {
                out.add(s);
            }
        }
        return out;
    }
}
