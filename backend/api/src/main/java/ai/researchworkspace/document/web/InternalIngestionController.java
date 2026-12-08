package ai.researchworkspace.document.web;

import ai.researchworkspace.document.domain.ChunkInput;
import ai.researchworkspace.document.domain.IngestionClaim;
import ai.researchworkspace.document.domain.IngestionOutcome;
import ai.researchworkspace.document.service.IngestionService;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Ingestion worker callbacks (blueprint Ch.19.4), Python → Java, with an {@code agent-runtime} service token checked
 * by {@code InternalSecurityConfig}. Every call after the claim names the attempt it holds.
 */
@RestController
@RequestMapping("/internal/v1/ingestion-jobs/{jobId}")
class InternalIngestionController {

    record ClaimRequest(@NotBlank @Size(max = 100) String workerId) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record ClaimResponse(UUID ingestionJobId, int attemptNo, Instant leaseExpiresAt, UUID projectId, UUID documentId,
                         UUID documentVersionId, int versionNo, String filename, String sha256, long sizeBytes,
                         String stage, String sourceUrl, Map<String, String> extraction, int storedChunks,
                         String storedEmbeddingModel) {
        static ClaimResponse of(IngestionClaim c) {
            Map<String, String> extraction = new java.util.LinkedHashMap<>();
            extraction.put("putUrl", c.extractionPutUrl());
            extraction.put("getUrl", c.extractionGetUrl());
            return new ClaimResponse(c.ingestionJobId(), c.attemptNo(), c.leaseExpiresAt(), c.projectId(),
                    c.documentId(), c.documentVersionId(), c.versionNo(), c.filename(), c.sha256(), c.sizeBytes(),
                    c.stage(), c.sourceUrl(), extraction, c.storedChunks(), c.storedEmbeddingModel());
        }
    }

    record ProgressRequest(@NotNull @Min(1) Integer attemptNo, String stage, Boolean extracted) {}

    record LeaseResponse(Instant leaseExpiresAt) {}

    record ChunkItem(@NotNull @Min(0) Integer ordinal, @NotBlank String chunkType, String sectionPath,
                     @NotNull Integer pageStart, @NotNull Integer pageEnd, @NotBlank String content,
                     @NotNull @Min(0) Integer tokenCount, Map<String, Object> locator,
                     @NotNull List<Double> embedding) {
        ChunkInput toInput() {
            return new ChunkInput(ordinal, chunkType, sectionPath, pageStart, pageEnd, content, tokenCount, locator,
                    embedding);
        }
    }

    record ChunkBatch(@NotNull @Min(1) Integer attemptNo, @NotBlank String embeddingModel,
                      @NotEmpty @Size(max = 100) List<@Valid ChunkItem> chunks) {}

    record ChunkResponse(int stored) {}

    record CompleteRequest(@NotNull @Min(1) Integer attemptNo, @NotBlank String outcome, Integer pageCount,
                           Integer chunkCount, @Size(max = 100) String embeddingModel,
                           @Size(max = 100) String pipelineVersion, @Size(max = 50) List<String> warnings,
                           Map<String, Object> qualityReport, Map<String, Object> metadata,
                           @Size(max = 100) String errorCode, @Size(max = 2000) String message, Boolean retryable) {}

    record CompleteResponse(String jobStatus, String documentStatus) {}

    private final IngestionService ingestion;

    InternalIngestionController(IngestionService ingestion) {
        this.ingestion = ingestion;
    }

    @PostMapping("/claim")
    ClaimResponse claim(@PathVariable UUID jobId, @Valid @RequestBody ClaimRequest body) {
        return ClaimResponse.of(ingestion.claim(jobId, body.workerId()));
    }

    @PostMapping("/progress")
    LeaseResponse progress(@PathVariable UUID jobId, @Valid @RequestBody ProgressRequest body) {
        return new LeaseResponse(ingestion.progress(jobId, body.attemptNo(), body.stage(),
                Boolean.TRUE.equals(body.extracted())));
    }

    @PutMapping("/chunks")
    ChunkResponse chunks(@PathVariable UUID jobId, @Valid @RequestBody ChunkBatch body) {
        return new ChunkResponse(ingestion.putChunks(jobId, body.attemptNo(), body.embeddingModel(),
                body.chunks().stream().map(ChunkItem::toInput).toList()));
    }

    @PostMapping("/complete")
    CompleteResponse complete(@PathVariable UUID jobId, @Valid @RequestBody CompleteRequest body) {
        var c = ingestion.complete(jobId, body.attemptNo(), new IngestionOutcome(body.outcome(), body.pageCount(),
                body.chunkCount(), body.embeddingModel(), body.pipelineVersion(), body.warnings(),
                body.qualityReport(), body.metadata(), body.errorCode(), body.message(),
                Boolean.TRUE.equals(body.retryable())));
        return new CompleteResponse(c.jobStatus(), c.documentStatus().name());
    }
}
