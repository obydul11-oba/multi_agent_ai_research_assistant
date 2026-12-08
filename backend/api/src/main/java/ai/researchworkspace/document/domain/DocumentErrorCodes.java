package ai.researchworkspace.document.domain;

/** Error codes of the document endpoints (Ch.20.10, Ch.20.2). */
public final class DocumentErrorCodes {
    /** The same file (SHA-256) is already in the project; the problem carries {@code documentId}. */
    public static final String DUPLICATE_DOCUMENT = "DUPLICATE_DOCUMENT";
    /** Completion was called but nothing was uploaded under the registered key. */
    public static final String UPLOAD_MISSING = "UPLOAD_MISSING";
    /** The stored object does not match the registration or is not a PDF; it has been deleted. */
    public static final String FILE_REJECTED = "FILE_REJECTED";
    /** A run that has not finished names this document in its input. */
    public static final String DOCUMENT_IN_USE = "DOCUMENT_IN_USE";
    /** The project holds the maximum number of documents or bytes (Ch.20.10 "quota"). */
    public static final String QUOTA_EXCEEDED = "QUOTA_EXCEEDED";
    /** Completion of a document that is being deleted or has no pending upload. */
    public static final String NOT_PENDING = "NOT_PENDING";

    /** Ingestion callback from an attempt that no longer holds the job (lease lost, cancelled, finished). */
    public static final String ATTEMPT_SUPERSEDED = "ATTEMPT_SUPERSEDED";
    /** The ingestion job is not waiting to be claimed. */
    public static final String JOB_NOT_CLAIMABLE = "JOB_NOT_CLAIMABLE";
    /** Completion reports chunks the Core does not hold. */
    public static final String CHUNKS_INCOMPLETE = "CHUNKS_INCOMPLETE";

    private DocumentErrorCodes() {}
}
