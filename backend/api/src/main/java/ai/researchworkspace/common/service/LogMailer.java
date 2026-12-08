package ai.researchworkspace.common.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Development mailer: logs the message instead of sending it, links included. Never use it where real users sign
 * up: the links grant account access. The production profile requires {@code rw.mail.provider=smtp}.
 */
public class LogMailer implements Mailer {
    private static final Logger log = LoggerFactory.getLogger(LogMailer.class);

    @Override
    public void send(String to, String subject, String body) {
        log.info("[dev mail] to={} subject=\"{}\"\n{}", to, subject, body);
    }
}
