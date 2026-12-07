package ai.researchworkspace.storage.domain;

/** A URL limited to one object and one method, valid for {@code expiresInSeconds} (Ch.15.3, Ch.20.10). */
public record PresignedUrl(String url, String method, long expiresInSeconds) {}
