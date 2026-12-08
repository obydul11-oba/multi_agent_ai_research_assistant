package ai.researchworkspace.data.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.data.domain.CsvProfile;
import ai.researchworkspace.data.domain.DataFile;
import ai.researchworkspace.data.domain.DataFilePolicy;
import ai.researchworkspace.data.service.DataFileService;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.security.core.annotation.AuthenticationPrincipal;

/**
 * Data files API (FR-18, D86). Like documents, the bytes go straight to object storage through a presigned PUT; the
 * completion call makes the Core check and profile the file. 415 for anything but CSV, 413 above 10 MB.
 */
@RestController
class DataFileController {

    record DataFileUploadRequest(String filename, Long sizeBytes, String mimeType, String sha256) {}

    record DataFileUploadUrl(String url, String method, long expiresInSeconds) {}

    record DataFileColumnView(String name, String type, int missing, int distinct) {
        static DataFileColumnView of(CsvProfile.Column c) {
            return new DataFileColumnView(c.name(), c.type(), c.missing(), c.distinct());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record DataFileView(UUID dataFileId, String filename, String status, long sizeBytes, Integer rowCount,
                        List<DataFileColumnView> columns, String failureReason, Instant createdAt,
                        Instant completedAt) {
        static DataFileView of(DataFile f) {
            return new DataFileView(f.id(), f.filename(), f.status(), f.sizeBytes(), f.rowCount(),
                    f.columns().stream().map(DataFileColumnView::of).toList(), f.failureReason(), f.createdAt(),
                    f.completedAt());
        }
    }

    record DataFileRegisterResponse(DataFileView dataFile, DataFileUploadUrl upload) {}

    record DataFileListResponse(List<DataFileView> items) {}

    private final DataFileService files;

    DataFileController(DataFileService files) {
        this.files = files;
    }

    @PostMapping("/api/v1/projects/{projectId}/data-files")
    ResponseEntity<DataFileRegisterResponse> register(@AuthenticationPrincipal AuthenticatedUser user,
                                                      @PathVariable UUID projectId,
                                                      @RequestBody DataFileUploadRequest body) {
        var r = files.register(user.id(), projectId,
                new DataFilePolicy.Request(body.filename(), body.sizeBytes(), body.mimeType(), body.sha256()));
        var u = r.upload();
        return ResponseEntity.created(URI.create("/api/v1/projects/" + projectId + "/data-files/" + r.file().id()))
                .body(new DataFileRegisterResponse(DataFileView.of(r.file()),
                        new DataFileUploadUrl(u.url(), u.method(), u.expiresInSeconds())));
    }

    @PostMapping("/api/v1/projects/{projectId}/data-files/{dataFileId}/complete")
    DataFileView complete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                          @PathVariable UUID dataFileId) {
        return DataFileView.of(files.complete(user.id(), projectId, dataFileId));
    }

    @GetMapping("/api/v1/projects/{projectId}/data-files")
    DataFileListResponse list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId) {
        return new DataFileListResponse(files.list(user.id(), projectId).stream().map(DataFileView::of).toList());
    }

    @GetMapping("/api/v1/projects/{projectId}/data-files/{dataFileId}")
    DataFileView get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                     @PathVariable UUID dataFileId) {
        return DataFileView.of(files.get(user.id(), projectId, dataFileId));
    }

    @DeleteMapping("/api/v1/projects/{projectId}/data-files/{dataFileId}")
    ResponseEntity<Void> delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                @PathVariable UUID dataFileId) {
        files.delete(user.id(), projectId, dataFileId);
        return ResponseEntity.noContent().build();
    }
}
