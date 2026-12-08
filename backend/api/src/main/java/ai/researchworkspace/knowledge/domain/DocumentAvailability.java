package ai.researchworkspace.knowledge.domain;

import java.util.UUID;

/**
 * A document in a search scope that cannot be read (Ch.8.2 {@code omittedDocuments}, Ch.23.8): still processing,
 * failed, deleted or unknown. {@code status} is the document status, or NOT_FOUND.
 */
public record DocumentAvailability(UUID documentId, String filename, String status) {}
