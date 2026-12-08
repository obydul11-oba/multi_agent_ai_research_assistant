package ai.researchworkspace.knowledge.domain;

/** Error codes of the Knowledge Hub (blueprint Ch.20.11, Ch.15.6). */
public final class KnowledgeErrorCodes {
    /** The finding's version changed since the client read it. */
    public static final String VERSION_CONFLICT = "VERSION_CONFLICT";
    /** An UNVERIFIED finding needs {@code acknowledgeUnverified: true} and a note to be approved. */
    public static final String ACK_REQUIRED = "ACK_REQUIRED";
    /** The finding's review status does not allow this action (e.g. approving a SUPERSEDED finding). */
    public static final String NOT_REVIEWABLE = "NOT_REVIEWABLE";
    /** Bulk approval only takes SUPPORTED findings whose evidence all has verdict SUPPORTS. */
    public static final String BULK_NOT_ALLOWED = "BULK_NOT_ALLOWED";
    /** The source is not an open merge proposal (no {@code duplicate_of_id}, or already merged). */
    public static final String NOT_A_MERGE_PROPOSAL = "NOT_A_MERGE_PROPOSAL";
    /** Dismissing the proposal would leave two sources with the same DOI. */
    public static final String DUPLICATE_DOI = "DUPLICATE_DOI";

    private KnowledgeErrorCodes() {}
}
