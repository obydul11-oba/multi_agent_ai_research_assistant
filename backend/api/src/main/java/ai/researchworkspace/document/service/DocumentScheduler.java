package ai.researchworkspace.document.service;

import java.util.function.IntSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Timers for {@link DocumentMaintenance}. Off when {@code rw.documents.scheduling-enabled=false}, as in tests, which
 * drive the passes by hand.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "rw.documents.scheduling-enabled", havingValue = "true", matchIfMissing = true)
class DocumentScheduler {
    private static final Logger log = LoggerFactory.getLogger(DocumentScheduler.class);

    private final DocumentMaintenance maintenance;
    private final IngestionService ingestion;

    DocumentScheduler(DocumentMaintenance maintenance, IngestionService ingestion) {
        this.maintenance = maintenance;
        this.ingestion = ingestion;
    }

    /** Ch.19.7 "Worker dies": jobs whose lease ran out go back to the queue or fail after the last attempt. */
    @Scheduled(fixedDelay = 15_000, initialDelay = 15_000)
    void reap() {
        run("ingestion reaper", ingestion::reapOnce);
    }

    @Scheduled(fixedDelay = 500, initialDelay = 2_000)
    void relay() {
        run("ingest relay", maintenance::relayOnce);
    }

    @Scheduled(fixedDelay = 10_000, initialDelay = 10_000)
    void purge() {
        run("document purge", maintenance::purgeOnce);
    }

    @Scheduled(fixedDelay = 600_000, initialDelay = 60_000)
    void sweep() {
        run("upload sweeper", maintenance::sweepOnce);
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
