package ai.researchworkspace.data.domain;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.ErrorCodes;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validation of a data file registration and its object key (FR-18, Ch.25 uploads). Pure: no I/O. */
public final class DataFilePolicy {
    public static final String CSV = "text/csv";
    /** Browsers on some systems label CSV files as Excel or plain text; the bytes are checked at completion. */
    public static final Set<String> ACCEPTED_TYPES = Set.of(CSV, "application/vnd.ms-excel", "text/plain",
            "application/csv");
    public static final long MAX_BYTES = 10L * 1024 * 1024;
    public static final int MAX_PER_PROJECT = 50;
    public static final int FILENAME_MAX = 255;
    /** Presigned PUT lifetime (as for documents, Ch.20.10: 600 s). */
    public static final java.time.Duration UPLOAD_TTL = java.time.Duration.ofSeconds(600);
    /** How long a PENDING file may wait for its upload before the sweeper removes it (Ch.27.1: 24 h). */
    public static final java.time.Duration PENDING_RETENTION = java.time.Duration.ofHours(24);
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\x7f]");

    public record Request(String filename, Long sizeBytes, String mimeType, String sha256) {}

    public record Checked(String filename, long sizeBytes, String sha256) {}

    /** 400 for malformed fields, 415 for anything but a .csv file, 413 above 10 MB. */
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
        if (!(mime.isEmpty() || ACCEPTED_TYPES.contains(mime)) || !name.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            throw new ApiException(415, ErrorCodes.UNSUPPORTED_MEDIA_TYPE, "Only CSV files can be uploaded as data");
        }
        if (r.sizeBytes() > MAX_BYTES) {
            throw new ApiException(413, ErrorCodes.PAYLOAD_TOO_LARGE, "Data files may be at most 10 MB");
        }
        return new Checked(name, r.sizeBytes(), r.sha256().toLowerCase(Locale.ROOT));
    }

    /** {@code projects/{projectId}/data/{dataFileId}.csv}; never the user's file name. */
    public static String objectKey(UUID projectId, UUID dataFileId) {
        return "projects/" + projectId + "/data/" + dataFileId + ".csv";
    }

    private static String baseName(String name) {
        int cut = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        return cut >= 0 ? name.substring(cut + 1).strip() : name;
    }

    private DataFilePolicy() {}
}
