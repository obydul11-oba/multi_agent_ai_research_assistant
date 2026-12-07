package ai.researchworkspace.document.domain;

import java.util.Set;

/** {@code documents.status} (Ch.17.3, Ch.15.3). READY and PARTIAL are usable by agents; DELETING is never shown. */
public enum DocumentStatus {
    PENDING_UPLOAD, UPLOADED, PROCESSING, READY, PARTIAL, FAILED, DELETING;

    public static final Set<DocumentStatus> USABLE = Set.of(READY, PARTIAL);

    public boolean usable() {
        return USABLE.contains(this);
    }
}
