package ai.researchworkspace.auth.domain;

/** Error codes of the auth endpoints (blueprint Ch.20.3). */
public final class AuthErrorCodes {
    public static final String EMAIL_TAKEN = "EMAIL_TAKEN";
    public static final String BAD_CREDENTIALS = "BAD_CREDENTIALS";
    /** Sign-in with a correct password before the address was confirmed (when verification is required). */
    public static final String EMAIL_NOT_VERIFIED = "EMAIL_NOT_VERIFIED";
    /** An emailed link that is unknown, already used or expired. */
    public static final String TOKEN_INVALID = "TOKEN_INVALID";

    private AuthErrorCodes() {}
}
