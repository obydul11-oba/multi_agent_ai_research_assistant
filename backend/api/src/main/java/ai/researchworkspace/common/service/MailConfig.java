package ai.researchworkspace.common.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class MailConfig {
    @Bean
    @ConditionalOnMissingBean
    Mailer mailer(MailProperties props, org.springframework.core.env.Environment env) {
        if ("log".equals(props.provider()) && env.matchesProfiles("prod")) {
            // The log mailer writes account links to the log: never where real users sign up.
            throw new IllegalStateException("rw.mail.provider=log is not allowed in the prod profile; use smtp");
        }
        return switch (props.provider()) {
            case "log" -> new LogMailer();
            case "smtp" -> new SmtpMailer(props);
            default -> throw new IllegalStateException("rw.mail.provider must be log or smtp: " + props.provider());
        };
    }
}
