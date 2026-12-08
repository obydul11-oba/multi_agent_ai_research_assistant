package ai.researchworkspace.document.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * What the ingestion worker receives at claim (Ch.19.4 "receive presigned URLs"): the file, where to save and find the
 * extraction, and how far an earlier attempt got ({@code storedChunks} under {@code storedEmbeddingModel}).
 */
public record IngestionClaim(UUID ingestionJobId, int attemptNo, Instant leaseExpiresAt, UUID projectId,
                             UUID documentId, UUID documentVersionId, int versionNo, String filename, String sha256,
                             long sizeBytes, String stage, String sourceUrl, String extractionPutUrl,
                             String extractionGetUrl, int storedChunks, String storedEmbeddingModel) {}
