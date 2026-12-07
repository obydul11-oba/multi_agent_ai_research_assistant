package ai.researchworkspace.auth.domain;

import java.io.Serial;
import java.io.Serializable;
import java.util.UUID;

/**
 * The principal stored in the server-side session (ADR-012). Holds no credentials. Controllers read it with
 * {@code @AuthenticationPrincipal}; the blueprint's {@code expression = "id"} works against {@link #id()}.
 */
public record AuthenticatedUser(UUID id, String email, String displayName, String platformRole)
        implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    public boolean admin() {
        return "ADMIN".equals(platformRole);
    }
}
