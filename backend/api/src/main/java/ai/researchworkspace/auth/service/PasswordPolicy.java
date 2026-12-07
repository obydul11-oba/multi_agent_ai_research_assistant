package ai.researchworkspace.auth.service;

import ai.researchworkspace.common.domain.ApiException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import org.springframework.stereotype.Component;

/**
 * Registration password rules (blueprint Ch.20.3): 12-128 characters and not on a breached-password list.
 *
 * <p>The list is the 12+ character entries of the SecLists "xato-net-10-million-passwords-1000000" file
 * (46k entries, lower-cased), bundled so no external call is needed. Comparison is case-insensitive.
 */
@Component
public class PasswordPolicy {
    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 128;
    private static final String LIST = "/security/common-passwords-12plus.txt.gz";

    private final Set<String> breached;

    public PasswordPolicy() {
        this.breached = load();
    }

    /** Throws 400 VALIDATION_FAILED with a readable reason when the password is not acceptable. */
    public void check(String password, String email) {
        if (password == null) {
            throw ApiException.badRequest("password is required");
        }
        int length = password.codePointCount(0, password.length());
        if (length < MIN_LENGTH || length > MAX_LENGTH) {
            throw ApiException.badRequest("password must be " + MIN_LENGTH + "-" + MAX_LENGTH + " characters");
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (breached.contains(lower)) {
            throw ApiException.badRequest("password appears in a list of breached passwords; choose another");
        }
        if (email != null) {
            String local = email.toLowerCase(Locale.ROOT).split("@", 2)[0];
            if (local.length() >= 4 && lower.contains(local)) {
                throw ApiException.badRequest("password must not contain your email address");
            }
        }
    }

    int listSize() {
        return breached.size();
    }

    private static Set<String> load() {
        try (InputStream raw = PasswordPolicy.class.getResourceAsStream(LIST)) {
            if (raw == null) {
                throw new IllegalStateException("missing resource " + LIST);
            }
            Set<String> set = new HashSet<>(64_000);
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(new GZIPInputStream(raw), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) {
                    if (!line.isBlank()) {
                        set.add(line.strip().toLowerCase(Locale.ROOT));
                    }
                }
            }
            return Set.copyOf(set);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
