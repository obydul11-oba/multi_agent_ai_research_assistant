package ai.researchworkspace.project.service;

import ai.researchworkspace.auth.service.AccountEmailService;
import java.util.function.IntSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Retention timers (Ch.17.8): project purge hourly, expired email tokens daily. Off with
 * {@code rw.maintenance.scheduling-enabled=false}, as in tests, which call the passes directly.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "rw.maintenance.scheduling-enabled", havingValue = "true", matchIfMissing = true)
class MaintenanceScheduler {
    private static final Logger log = LoggerFactory.getLogger(MaintenanceScheduler.class);

    private final ProjectPurge purge;
    private final AccountEmailService emails;

    MaintenanceScheduler(ProjectPurge purge, AccountEmailService emails) {
        this.purge = purge;
        this.emails = emails;
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 300_000)
    void purgeProjects() {
        run("project purge", purge::purgeOnce);
    }

    @Scheduled(fixedDelay = 86_400_000, initialDelay = 600_000)
    void deleteExpiredTokens() {
        run("auth token retention", emails::deleteExpiredTokens);
    }

    private static void run(String name, IntSupplier pass) {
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
