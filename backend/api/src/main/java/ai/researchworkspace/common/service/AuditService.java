package ai.researchworkspace.common.service;

import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.repository.AuditRepository;
import org.springframework.stereotype.Service;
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
}
