package ai.researchworkspace.execution.domain;

import static org.assertj.core.api.Assertions.assertThat;

import ai.researchworkspace.execution.domain.RetryPolicy.ErrorClass;
import java.time.Duration;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

/** Blueprint Ch.13.3 "Retries". */
class RetryPolicyTest {
    @Test
    void transientRetriesWhileAttemptsRemain() {
        assertThat(RetryPolicy.shouldRetry(ErrorClass.TRANSIENT, 1, 3, 0)).isTrue();
        assertThat(RetryPolicy.shouldRetry(ErrorClass.TRANSIENT, 2, 3, 0)).isTrue();
        assertThat(RetryPolicy.shouldRetry(ErrorClass.TRANSIENT, 3, 3, 0)).isFalse();
    }

    @Test
    void outputRetriesOnceAndOthersNever() {
        assertThat(RetryPolicy.shouldRetry(ErrorClass.OUTPUT, 1, 3, 0)).isTrue();
        assertThat(RetryPolicy.shouldRetry(ErrorClass.OUTPUT, 2, 3, 1)).isFalse();
        for (ErrorClass c : new ErrorClass[] {ErrorClass.INPUT, ErrorClass.POLICY, ErrorClass.INTERNAL}) {
            assertThat(RetryPolicy.shouldRetry(c, 1, 3, 0)).isFalse();
        }
        assertThat(RetryPolicy.parse("nonsense")).isEqualTo(ErrorClass.INTERNAL);
        assertThat(RetryPolicy.parse(null)).isEqualTo(ErrorClass.INTERNAL);
    }

    @Test
    void backoffIsAbout10s40s160sWithJitterAndHonoursRetryAfter() {
        RandomGenerator mid = new java.util.Random(1) {
            @Override public double nextDouble() { return 0.5; }
        };
        assertThat(RetryPolicy.backoff(1, null, mid)).isEqualTo(Duration.ofSeconds(10));
        assertThat(RetryPolicy.backoff(2, null, mid)).isEqualTo(Duration.ofSeconds(40));
        assertThat(RetryPolicy.backoff(3, null, mid)).isEqualTo(Duration.ofSeconds(160));
        RandomGenerator any = RandomGenerator.getDefault();
        for (int i = 0; i < 50; i++) {
            Duration d = RetryPolicy.backoff(1, null, any);
            assertThat(d).isBetween(Duration.ofSeconds(8), Duration.ofSeconds(12));
        }
        assertThat(RetryPolicy.backoff(1, Duration.ofSeconds(90), mid)).isEqualTo(Duration.ofSeconds(90));
    }
}
