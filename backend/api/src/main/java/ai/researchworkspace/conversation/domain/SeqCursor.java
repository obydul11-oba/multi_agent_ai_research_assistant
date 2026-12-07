package ai.researchworkspace.conversation.domain;

import ai.researchworkspace.common.domain.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Opaque cursor for message lists ordered by {@code seq} ascending. */
public record SeqCursor(long afterSeq) {
    public String encode() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(("s" + afterSeq).getBytes(StandardCharsets.UTF_8));
    }

    public static long decode(String value) {
        if (value == null || value.isBlank()) {
            return 0;
        }
        try {
            String s = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
            if (!s.startsWith("s")) {
                throw new IllegalArgumentException();
            }
            return Long.parseLong(s.substring(1));
        } catch (RuntimeException e) {
            throw ApiException.badRequest("cursor is invalid");
        }
    }
}
