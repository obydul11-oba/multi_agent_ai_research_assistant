package ai.researchworkspace.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Timers for {@link ExecutionMaintenance} (Ch.13.3: leases of 60 s renewed every 15 s; Ch.19.3: reconcile after
 * 2 min). Off when {@code rw.execution.scheduling-enabled=false}, as in tests, which drive the passes by hand.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "rw.execution.scheduling-enabled", havingValue = "true", matchIfMissing = true)
class ExecutionScheduler {
    private static final Logger log = LoggerFactory.getLogger(ExecutionScheduler.class);

    private final ExecutionMaintenance maintenance;

    ExecutionScheduler(ExecutionMaintenance maintenance) {
        this.maintenance = maintenance;
    }

    @Scheduled(fixedDelay = 500, initialDelay = 2_000)
    void relay() {
        run("relay", maintenance::relayOnce);
    }

    @Scheduled(fixedDelay = 5_000, initialDelay = 5_000)
    void reap() {
        run("reaper", maintenance::reapOnce);
    }

    @Scheduled(fixedDelay = 15_000, initialDelay = 10_000)
    void sweep() {
        run("sweeper", maintenance::sweepOnce);
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    void reconcile() {
        run("reconciler", maintenance::reconcileOnce);
    }

    private static void run(String name, java.util.function.IntSupplier pass) {
        try {
            int n = pass.getAsInt();
            if (n > 0) {
                log.info("{} handled {} item(s)", name, n);
            }
        } catch (RuntimeException e) {
            log.warn("{} pass failed: {}", name, e.toString());
        }
    }
}
