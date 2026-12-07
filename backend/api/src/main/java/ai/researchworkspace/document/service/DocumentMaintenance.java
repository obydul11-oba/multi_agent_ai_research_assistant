package ai.researchworkspace.document.service;

import ai.researchworkspace.common.repository.OutboxRepository;
import ai.researchworkspace.common.repository.StreamPublisher;
import ai.researchworkspace.document.domain.Document;
import ai.researchworkspace.document.domain.DocumentCommands;
import ai.researchworkspace.document.domain.DocumentLimits;
import ai.researchworkspace.document.repository.DocumentRepository;
import ai.researchworkspace.document.repository.IngestionJobRepository;
import ai.researchworkspace.document.repository.UploadRepository;
import ai.researchworkspace.knowledge.service.DocumentKnowledge;
import ai.researchworkspace.storage.repository.ObjectStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Background passes of the document module, each callable by hand in tests:
 * <ul>
 *   <li>{@link #relayOnce}: publishes INGEST commands from the outbox to {@code rw:ingestion-commands} (Ch.19.3);</li>
 *   <li>{@link #purgeOnce}: deletes the files and rows of documents in DELETING (Ch.17.8, Ch.20.10);</li>
 *   <li>{@link #sweepOnce}: removes uploads never completed within the retention (Ch.27.1: 24 h).</li>
 * </ul>
 * Objects are deleted while the row lock is held and before the rows, so a failure leaves the row to retry; deleting
 * a missing object succeeds, so a retry is safe.
 */
@Service
public class DocumentMaintenance {
    private static final Logger log = LoggerFactory.getLogger(DocumentMaintenance.class);
    static final int BATCH = 50;
    static final int PURGE_BATCH = 20;

    private final OutboxRepository outbox;
    private final StreamPublisher streams;
    private final DocumentRepository documents;
    private final UploadRepository uploads;
    private final IngestionJobRepository jobs;
    private final ObjectStore store;
    private final DocumentKnowledge knowledge;
    private final DocumentLimits limits;
    private final TransactionTemplate tx;
    private final Clock clock;

    public DocumentMaintenance(OutboxRepository outbox, StreamPublisher streams, DocumentRepository documents,
                               UploadRepository uploads, IngestionJobRepository jobs, ObjectStore store,
                               DocumentKnowledge knowledge, DocumentLimits limits,
                               PlatformTransactionManager transactions, Clock clock) {
        this.outbox = outbox;
        this.streams = streams;
        this.documents = documents;
        this.uploads = uploads;
        this.jobs = jobs;
        this.store = store;
        this.knowledge = knowledge;
        this.limits = limits;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /** Publishes due INGEST rows; commands for cancelled jobs are dropped. Returns the number published. */
    public int relayOnce() {
        Integer n = tx.execute(s -> {
            int published = 0;
            for (OutboxRepository.Pending p : outbox.lockDue(DocumentCommands.STREAM, BATCH)) {
                if (!jobs.isOpen(p.aggregateId())) {
                    outbox.markPublished(p.id());
                    continue;
                }
                try {
                    Map<String, String> fields = new LinkedHashMap<>();
                    p.payload().forEach((k, v) -> fields.put(k, String.valueOf(v)));
                    streams.publish(p.stream(), fields);
                } catch (RuntimeException e) {
                    log.warn("outbox publish failed for row {}: {}", p.id(), e.toString());
                    outbox.markFailed(p.id(), Duration.ofSeconds(Math.min(60, 1L << Math.min(p.attempts(), 6))));
                    continue;
                }
                outbox.markPublished(p.id());
                published++;
            }
            return published;
        });
        return n == null ? 0 : n;
    }

    /** Deletes files and rows of documents in DELETING, one per transaction. Returns the documents purged. */
    public int purgeOnce() {
        int purged = 0;
        for (int i = 0; i < PURGE_BATCH; i++) {
            Boolean done = tx.execute(s -> {
                List<Document> next = documents.lockDeleting(1);
                if (next.isEmpty()) {
                    return false;
                }
                Document d = next.getFirst();
                store.delete(documents.objectKeys(d.id()));
                if (d.sourceId() != null) {   // evidence written after the DELETE call is released too
                    knowledge.releaseDocument(d.projectId(), d.id(), d.sourceId());
                }
                documents.hardDelete(d.projectId(), d.id());
                return true;
            });
            if (!Boolean.TRUE.equals(done)) {
                break;
            }
            purged++;
        }
        return purged;
    }

    /** Removes uploads never completed and documents that never received a file. Returns the rows removed. */
    public int sweepOnce() {
        Instant cutoff = clock.instant().minus(limits.pendingRetention());
        Integer n = tx.execute(s -> {
            int removed = 0;
            for (UploadRepository.Stale u : uploads.abandoned(cutoff, BATCH)) {
                store.delete(u.objectKey());
                uploads.delete(u.id());
                removed++;
            }
            for (Document d : documents.abandoned(cutoff, BATCH)) {
                store.delete(documents.objectKeys(d.id()));
                documents.hardDelete(d.projectId(), d.id());
                removed++;
            }
            return removed;
        });
        return n == null ? 0 : n;
    }
}
