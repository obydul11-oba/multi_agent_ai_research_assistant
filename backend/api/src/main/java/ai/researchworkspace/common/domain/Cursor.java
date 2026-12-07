package ai.researchworkspace.common.domain;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque keyset cursor for lists ordered by {@code (timestamp DESC, id DESC)}. Encoded as URL-safe base64 of
 * {@code "<epoch-micros>|<uuid>"}; clients must treat it as opaque.
 */
public record Cursor(Instant at, UUID id) {

    public String encode() {
        long micros = at.getEpochSecond() * 1_000_000L + at.getNano() / 1_000;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((micros + "|" + id).getBytes(StandardCharsets.UTF_8));
    }

    /** Null for a null or blank cursor; 400 VALIDATION_FAILED for one that does not decode. */
    public static Cursor decode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8).split("\\|", 2);
            long micros = Long.parseLong(parts[0]);
            return new Cursor(Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L),
                    Math.floorMod(micros, 1_000_000L) * 1_000L), UUID.fromString(parts[1]));
        } catch (RuntimeException e) {
            throw ApiException.badRequest("cursor is invalid");
        }
    }
}
