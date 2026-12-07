package ai.researchworkspace.document.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.researchworkspace.common.domain.ApiException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UploadPolicyTest {
    static final String SHA = "ab".repeat(32);

    static UploadPolicy.Request req(String name, Long size, String mime, String sha) {
        return new UploadPolicy.Request(name, size, mime, sha);
    }

    static int status(UploadPolicy.Request r) {
        try {
            UploadPolicy.check(r);
            return 0;
        } catch (ApiException e) {
            return e.status();
        }
    }

    @Test
    void acceptsAPdfAndNormalises() {
        var c = UploadPolicy.check(req("C:\\Users\\me\\Paper One.PDF", 1000L, " Application/PDF ", SHA.toUpperCase()));
        assertThat(c.filename()).isEqualTo("Paper One.PDF");
        assertThat(c.mimeType()).isEqualTo("application/pdf");
        assertThat(c.sha256()).isEqualTo(SHA);
    }

    @Test
    void statusCodesFollowTheBlueprint() {
        assertThat(status(req("a.docx", 10L, "application/msword", SHA))).isEqualTo(415);
        assertThat(status(req("a.txt", 10L, "application/pdf", SHA))).isEqualTo(415);
        assertThat(status(req("a.pdf", 10L, "text/plain", SHA))).isEqualTo(415);
        assertThat(status(req("a.pdf", DocumentLimits.MAX_FILE_BYTES + 1, "application/pdf", SHA))).isEqualTo(413);
        assertThat(status(req("a.pdf", DocumentLimits.MAX_FILE_BYTES, "application/pdf", SHA))).isZero();
        assertThat(status(req(null, 10L, "application/pdf", SHA))).isEqualTo(400);
        assertThat(status(req("a.pdf", 0L, "application/pdf", SHA))).isEqualTo(400);
        assertThat(status(req("a.pdf", null, "application/pdf", SHA))).isEqualTo(400);
        assertThat(status(req("a.pdf", 10L, "application/pdf", "xyz"))).isEqualTo(400);
        assertThat(status(req("bad\u0000name.pdf", 10L, "application/pdf", SHA))).isEqualTo(400);
        assertThat(status(req("x".repeat(256) + ".pdf", 10L, "application/pdf", SHA))).isEqualTo(400);
    }

    @Test
    void keysNeverContainTheFileName() {
        UUID p = UUID.randomUUID();
        UUID d = UUID.randomUUID();
        assertThat(UploadPolicy.objectKey(p, d, 2)).isEqualTo("projects/" + p + "/documents/" + d + "/v2.pdf");
    }

    @Test
    void rejectionNamesTheFirstMismatch() {
        var u = new PendingUpload(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, "k", "a.pdf", SHA, 100,
                "application/pdf", UUID.randomUUID(), Instant.now(), Instant.now());
        assertThat(UploadPolicy.rejection(u, 100, SHA, true)).isNull();
        assertThat(UploadPolicy.rejection(u, 100, SHA.toUpperCase(), true)).isNull();
        assertThat(UploadPolicy.rejection(u, 99, SHA, true)).contains("99 bytes");
        assertThat(UploadPolicy.rejection(u, 100, SHA, false)).isEqualTo("The file is not a PDF");
        assertThat(UploadPolicy.rejection(u, 100, "cd".repeat(32), true)).contains("SHA-256");
        assertThat(UploadPolicy.rejection(u, DocumentLimits.MAX_FILE_BYTES + 1, SHA, true)).contains("50 MB");
    }

    @Test
    void provisionalTitleComesFromTheFileName() {
        assertThat(UploadPolicy.provisionalTitle("rice_blast_survey.pdf")).isEqualTo("rice blast survey");
        assertThat(UploadPolicy.provisionalTitle(".pdf")).isEqualTo(".pdf");
    }

    @Test
    void badRequestsCarryTheValidationCode() {
        assertThatThrownBy(() -> UploadPolicy.check(null)).isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("VALIDATION_FAILED");
    }
}
