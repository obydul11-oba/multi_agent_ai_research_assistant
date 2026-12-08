package ai.researchworkspace.project.service;

import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.project.repository.ProjectRepository;
import ai.researchworkspace.storage.repository.ObjectStore;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ch.17.8 / Ch.20.4: a deleted project is purged {@link ProjectService#DELETION_GRACE} after deletion: its object
 * storage folder ({@code projects/{id}/}: documents, extracts, data files) and then its rows, which cascade from
 * {@code projects}. The audit log keeps its entries (no foreign key), with a {@code project.purged} entry added.
 * Checkpoints are removed by the runtime's retention pass (D98). One project per transaction; objects first, so a
 * failure leaves the row for the next pass, and deleting objects again is harmless.
 */
@Service
public class ProjectPurge {
    static final int BATCH = 10;

    private final ProjectRepository projects;
    private final ObjectStore store;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    public ProjectPurge(ProjectRepository projects, ObjectStore store, AuditService audit,
                        PlatformTransactionManager transactions, Clock clock) {
        this.projects = projects;
        this.store = store;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /** Purges up to {@link #BATCH} projects past the window. Returns the number purged. */
    public int purgeOnce() {
        int purged = 0;
        for (int i = 0; i < BATCH; i++) {
            Optional<UUID> done = tx.execute(s -> {
                Optional<UUID> next = projects.lockPurgeable(clock.instant().minus(ProjectService.DELETION_GRACE));
                next.ifPresent(id -> {
                    int objects = store.deletePrefix("projects/" + id + "/");
                    projects.hardDelete(id);
                    audit.record(new AuditEvent(ActorType.SYSTEM, "project-purge", id, "project.purged", "project",
                            id.toString(), Outcome.ALLOWED, Map.of("objects", objects), null));
                });
                return next;
            });
            if (done == null || done.isEmpty()) {
                break;
            }
            purged++;
        }
        return purged;
    }
}
