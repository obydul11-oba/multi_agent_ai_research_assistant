package ai.researchworkspace.data.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Timer for {@link DataFileService#sweepOnce}; off with the document timers in tests. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "rw.documents.scheduling-enabled", havingValue = "true", matchIfMissing = true)
class DataFileScheduler {
    private static final Logger log = LoggerFactory.getLogger(DataFileScheduler.class);

    private final DataFileService files;

    DataFileScheduler(DataFileService files) {
        this.files = files;
    }

    @Scheduled(fixedDelay = 600_000, initialDelay = 90_000)
    void sweep() {
        try {
            int n = files.sweepOnce();
            if (n > 0) {
                log.info("data file sweeper removed {} pending file(s)", n);
            }
        } catch (RuntimeException e) {
            log.warn("data file sweep failed: {}", e.toString());
        }
    }
}
