package ai.researchworkspace.document.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.document.domain.DocumentSummary;
import ai.researchworkspace.document.domain.UploadPolicy;
import ai.researchworkspace.document.service.DocumentService;
import ai.researchworkspace.storage.domain.PresignedUrl;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Documents API (blueprint Ch.20.10). File bytes never pass through the Core: the browser PUTs to the presigned URL
 * and then calls {@code complete}. Field checks happen in {@link UploadPolicy}, so that the status codes follow the
 * blueprint (415 for a non-PDF, 413 above 50 MB, 400 otherwise).
 */
@RestController
class DocumentController {

    record UploadRequest(String filename, Long sizeBytes, String mimeType, String sha256) {
        UploadPolicy.Request toPolicy() {
            return new UploadPolicy.Request(filename, sizeBytes, mimeType, sha256);
        }
    }

    record UploadView(String url, String method, long expiresInSeconds) {
        static UploadView of(PresignedUrl u) {
            return new UploadView(u.url(), u.method(), u.expiresInSeconds());
        }
    }

    record RegisterResponse(UUID documentId, int versionNo, UploadView upload) {}

    record VersionResponse(int versionNo, UploadView upload) {}

    record CompleteResponse(UUID documentId, String status, int versionNo) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record DocumentView(UUID documentId, String filename, String status, Integer versionNo, Long sizeBytes,
                        Integer pageCount, Instant createdAt) {
        static DocumentView of(DocumentSummary d) {
            return new DocumentView(d.id(), d.filename(), d.status().name(), d.versionNo(), d.sizeBytes(),
                    d.pageCount(), d.createdAt());
        }
    }

    record ListResponse(List<DocumentView> items, String nextCursor) {}

    record StatusResponse(UUID documentId, String status, Integer versionNo, String stage, String jobStatus,
                          String errorCode, String errorMessage, Integer pageCount, List<String> warnings) {
        static StatusResponse of(DocumentService.Status s) {
            return new StatusResponse(s.documentId(), s.status().name(), s.versionNo(), s.stage(), s.jobStatus(),
                    s.errorCode(), s.errorMessage(), s.pageCount(), s.warnings());
        }
    }

    record ContentResponse(String url, long expiresInSeconds) {}

    record DeletionResponse(String status, int affectedFindings) {}

    private final DocumentService documents;

    DocumentController(DocumentService documents) {
        this.documents = documents;
    }

    @PostMapping("/api/v1/projects/{projectId}/documents")
    ResponseEntity<RegisterResponse> register(@AuthenticationPrincipal AuthenticatedUser user,
                                              @PathVariable UUID projectId, @RequestBody UploadRequest body) {
        var r = documents.register(user.id(), projectId, body.toPolicy());
        return ResponseEntity.created(URI.create("/api/v1/projects/" + projectId + "/documents/" + r.documentId()))
                .body(new RegisterResponse(r.documentId(), r.versionNo(), UploadView.of(r.upload())));
    }

    @PostMapping("/api/v1/projects/{projectId}/documents/{documentId}/versions")
    ResponseEntity<VersionResponse> registerVersion(@AuthenticationPrincipal AuthenticatedUser user,
                                                    @PathVariable UUID projectId, @PathVariable UUID documentId,
                                                    @RequestBody UploadRequest body) {
        var r = documents.registerVersion(user.id(), projectId, documentId, body.toPolicy());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new VersionResponse(r.versionNo(), UploadView.of(r.upload())));
    }

    @PostMapping("/api/v1/projects/{projectId}/documents/{documentId}/complete")
    ResponseEntity<CompleteResponse> complete(@AuthenticationPrincipal AuthenticatedUser user,
                                              @PathVariable UUID projectId, @PathVariable UUID documentId) {
        var c = documents.complete(user.id(), projectId, documentId);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new CompleteResponse(c.documentId(), c.status().name(), c.versionNo()));
    }

    @GetMapping("/api/v1/projects/{projectId}/documents")
    ListResponse list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                      @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        Page<DocumentSummary> page = documents.list(user.id(), projectId, cursor, limit);
        return new ListResponse(page.items().stream().map(DocumentView::of).toList(), page.nextCursor());
    }

    @GetMapping("/api/v1/projects/{projectId}/documents/{documentId}/status")
    StatusResponse status(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                          @PathVariable UUID documentId) {
        return StatusResponse.of(documents.status(user.id(), projectId, documentId));
    }

    @GetMapping("/api/v1/projects/{projectId}/documents/{documentId}/content")
    ContentResponse content(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                            @PathVariable UUID documentId, @RequestParam(required = false) Integer version) {
        PresignedUrl u = documents.content(user.id(), projectId, documentId, version);
        return new ContentResponse(u.url(), u.expiresInSeconds());
    }

    @DeleteMapping("/api/v1/projects/{projectId}/documents/{documentId}")
    ResponseEntity<DeletionResponse> delete(@AuthenticationPrincipal AuthenticatedUser user,
                                            @PathVariable UUID projectId, @PathVariable UUID documentId) {
        var d = documents.delete(user.id(), projectId, documentId);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new DeletionResponse(d.status().name(), d.affectedFindings()));
    }
}
