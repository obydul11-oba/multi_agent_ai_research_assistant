package ai.researchworkspace.storage.service;

import ai.researchworkspace.storage.domain.StorageProperties;
import ai.researchworkspace.storage.repository.ObjectStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Creates the bucket when the application starts (development; {@code rw.storage.create-bucket=false} in production,
 * where infrastructure provisions it). Storage being down does not stop the Core: uploads fail until it is back.
 */
@Service
class StorageStartup {
    private static final Logger log = LoggerFactory.getLogger(StorageStartup.class);

    private final ObjectStore store;
    private final StorageProperties props;

    StorageStartup(ObjectStore store, StorageProperties props) {
        this.store = store;
        this.props = props;
    }

    @EventListener(ApplicationReadyEvent.class)
    void ensureBucket() {
        if (!props.createBucket()) {
            return;
        }
        try {
            store.ensureBucket();
            if (!props.corsOrigins().isEmpty()) {
                store.allowBrowserOrigins(props.corsOrigins());
            }
        } catch (RuntimeException e) {
            log.warn("object storage at {} is not reachable: {}", props.endpoint(), e.toString());
        }
    }
}
