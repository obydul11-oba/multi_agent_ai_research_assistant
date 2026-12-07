package ai.researchworkspace.execution.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;
import org.junit.jupiter.api.Test;

/** Blueprint Ch.13.2: the compiled state machine and its transition table. */
class ExecutionStatusTest {
    @Test
    void terminalStatesNeverChange() {
        for (ExecutionStatus s : EnumSet.of(ExecutionStatus.COMPLETED, ExecutionStatus.FAILED, ExecutionStatus.CANCELLED)) {
            assertThat(s.terminal()).isTrue();
            assertThat(s.next()).isEmpty();
        }
    }

    @Test
    void transitionTableMatchesTheBlueprint() {
        assertThat(ExecutionStatus.CREATED.next()).containsExactlyInAnyOrder(
                ExecutionStatus.QUEUED, ExecutionStatus.FAILED, ExecutionStatus.CANCELLED);
        assertThat(ExecutionStatus.QUEUED.next()).containsExactlyInAnyOrder(
                ExecutionStatus.RUNNING, ExecutionStatus.FAILED, ExecutionStatus.CANCELLED);
        assertThat(ExecutionStatus.RUNNING.next()).containsExactlyInAnyOrder(ExecutionStatus.QUEUED,
                ExecutionStatus.WAITING_FOR_USER, ExecutionStatus.COMPLETED, ExecutionStatus.FAILED,
                ExecutionStatus.CANCELLED);
        assertThat(ExecutionStatus.WAITING_FOR_USER.next()).containsExactlyInAnyOrder(
                ExecutionStatus.QUEUED, ExecutionStatus.FAILED, ExecutionStatus.CANCELLED);
        // "any non-terminal -> CANCELLED"
        assertThat(ExecutionStatus.predecessorsOf(ExecutionStatus.CANCELLED)).containsExactlyInAnyOrder(
                ExecutionStatus.CREATED, ExecutionStatus.QUEUED, ExecutionStatus.RUNNING,
                ExecutionStatus.WAITING_FOR_USER);
        assertThat(ExecutionStatus.COMPLETED.canMoveTo(ExecutionStatus.QUEUED)).isFalse();
    }
}
