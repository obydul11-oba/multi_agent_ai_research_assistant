package ai.researchworkspace.auth.web;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;

/** Request and response bodies of /api/v1/auth (blueprint Ch.20.3). */
final class AuthDtos {

    record RegisterRequest(
            @NotBlank @Email @Size(max = 254) String email,
            @NotNull @Size(min = 12, max = 128) String password,
            @NotBlank @Size(max = 100) String displayName) {}

    record RegisterResponse(UUID id, String email, String displayName) {}

    record LoginRequest(@NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 128) String password) {}

    record LoginResponse(UUID id, String displayName, String csrfToken) {}

    record MeResponse(UUID id, String email, String displayName, String platformRole,
                      Map<String, Object> preferences, String csrfToken) {}

    /** Every field optional; a preference set to null is removed. */
    record UpdateMeRequest(@Size(min = 1, max = 100) String displayName, Map<String, Object> preferences) {}

    private AuthDtos() {}
}
