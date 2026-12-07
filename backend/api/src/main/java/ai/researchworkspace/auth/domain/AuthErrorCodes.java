package ai.researchworkspace.auth.domain;

/** Error codes of the auth endpoints (blueprint Ch.20.3). */
public final class AuthErrorCodes {
    public static final String EMAIL_TAKEN = "EMAIL_TAKEN";
    public static final String BAD_CREDENTIALS = "BAD_CREDENTIALS";

    private AuthErrorCodes() {}
}
