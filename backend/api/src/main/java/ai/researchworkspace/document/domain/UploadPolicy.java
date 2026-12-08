package ai.researchworkspace.document.domain;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.ErrorCodes;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Validation of an upload registration and of the stored file (Ch.20.10, Ch.22.1 "Validation" and "Storage" rows).
 * Pure: no I/O.
 */
public final class UploadPolicy {
    public static final String PDF = "application/pdf";
    /** Every PDF starts with these bytes (Ch.22.1 "%PDF magic bytes"). */
    public static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};
    public static final int FILENAME_MAX = 255;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\x7f]");

    /** A registration as received: {@code filename, sizeBytes, mimeType, sha256}. */
    public record Request(String filename, Long sizeBytes, String mimeType, String sha256) {}

    /** The registration after validation: filename stripped of any path, hash in lower case. */
    public record Checked(String filename, long sizeBytes, String mimeType, String sha256) {}

    /**
     * 400 for missing or malformed fields, 415 for anything but a PDF, 413 above 50 MB. The type is checked from both
     * the declared MIME type and the file name; the bytes are checked again at completion.
     */
    public static Checked check(Request r) {
        if (r == null || r.filename() == null || r.filename().isBlank()) {
            throw ApiException.badRequest("filename is required");
        }
        String name = baseName(r.filename().strip());
        if (name.isEmpty() || name.length() > FILENAME_MAX || CONTROL.matcher(name).find()) {
            throw ApiException.badRequest("filename must be 1-" + FILENAME_MAX + " printable characters");
        }
        if (r.sizeBytes() == null || r.sizeBytes() < 1) {
            throw ApiException.badRequest("sizeBytes must be a positive number");
        }
        if (r.sha256() == null || !SHA256.matcher(r.sha256().toLowerCase(Locale.ROOT)).matches()) {
            throw ApiException.badRequest("sha256 must be 64 hexadecimal characters");
        }
        String mime = r.mimeType() == null ? "" : r.mimeType().strip().toLowerCase(Locale.ROOT);
        if (!PDF.equals(mime) || !name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new ApiException(415, ErrorCodes.UNSUPPORTED_MEDIA_TYPE, "Only PDF files can be uploaded");
        }
        if (r.sizeBytes() > DocumentLimits.MAX_FILE_BYTES) {
            throw new ApiException(413, ErrorCodes.PAYLOAD_TOO_LARGE, "Files may be at most 50 MB");
        }
        return new Checked(name, r.sizeBytes(), PDF, r.sha256().toLowerCase(Locale.ROOT));
    }

    /**
     * Ch.22.1 "Storage": {@code projects/{projectId}/documents/{documentId}/v{n}.pdf}; never the user's file name.
     */
    public static String objectKey(UUID projectId, UUID documentId, int versionNo) {
        return "projects/" + projectId + "/documents/" + documentId + "/v" + versionNo + ".pdf";
    }

    /** Where the worker saves the raw extraction of a version, so a retry can skip parsing (Ch.22.1). */
    public static String extractionKey(UUID projectId, UUID documentId, int versionNo) {
        return "projects/" + projectId + "/documents/" + documentId + "/v" + versionNo + ".extract.json";
    }

    /** Why the stored object cannot be accepted, or null when it matches the registration and looks like a PDF. */
    public static String rejection(PendingUpload expected, long size, String sha256, boolean pdfMagic) {
        if (size > DocumentLimits.MAX_FILE_BYTES) {
            return "The file is larger than 50 MB";
        }
        if (size != expected.sizeBytes()) {
            return "The uploaded file has " + size + " bytes, not the " + expected.sizeBytes() + " registered";
        }
        if (!pdfMagic) {
            return "The file is not a PDF";
        }
        if (!expected.sha256().strip().equalsIgnoreCase(sha256)) {
            return "The file's SHA-256 does not match the registered hash";
        }
        return null;
    }

    /** Provisional source title from the file name, until extraction finds the real title (Ch.22.1 metadata). */
    public static String provisionalTitle(String filename) {
        String t = filename.replaceFirst("(?i)\\.pdf$", "").replaceAll("[_]+", " ").strip();
        return t.isEmpty() ? filename : t;
    }

    private static String baseName(String name) {
        int cut = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        return cut >= 0 ? name.substring(cut + 1).strip() : name;
    }

    private UploadPolicy() {}
}
