package ai.researchworkspace.common.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rw.mail.*}: which {@link Mailer} sends account emails. {@code provider} is {@code log} (default, development
 * only) or {@code smtp}.
 */
@ConfigurationProperties("rw.mail")
public record MailProperties(String provider, String from, String smtpHost, Integer smtpPort, String smtpUsername,
                             String smtpPassword, Boolean smtpStarttls) {
    public MailProperties {
        provider = provider == null || provider.isBlank() ? "log" : provider.strip().toLowerCase();
        from = from == null || from.isBlank() ? "Research Workspace <no-reply@localhost>" : from;
        smtpHost = smtpHost == null || smtpHost.isBlank() ? "localhost" : smtpHost;
        smtpPort = smtpPort == null ? 1025 : smtpPort;
        smtpStarttls = smtpStarttls != null && smtpStarttls;
    }
}
