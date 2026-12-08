package ai.researchworkspace.common.service;

/**
 * Sends plain-text email (Ch.25.1: verification and password reset links). Implementations: {@link LogMailer}
 * (development; writes the message to the log) and {@link SmtpMailer}; chosen by {@code rw.mail.provider}.
 */
public interface Mailer {
    void send(String to, String subject, String body);
}
