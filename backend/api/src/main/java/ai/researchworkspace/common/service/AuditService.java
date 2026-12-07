package ai.researchworkspace.common.service;

import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.repository.AuditRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Business entry point for recording security-relevant actions (blueprint Ch.25.1 "Audit logging").
 *
 * <p>Joins the caller's transaction, so an audit row commits or rolls back with the action it describes.
 */
@Service
public class AuditService {
    private final AuditRepository repository;

    public AuditService(AuditRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public long record(AuditEvent event) {
        return repository.insert(event);
    }

    /**
     * Commits in its own transaction, for events that must survive the caller's rollback, such as a permission
     * denial that is followed by an exception (Ch.25.1 "Audit logging: permission denial").
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public long recordIndependently(AuditEvent event) {
        return repository.insert(event);
    }
}
