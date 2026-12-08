package ai.researchworkspace.common.service;

import java.util.Properties;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/** SMTP delivery (any provider's SMTP relay; Mailpit in local Compose). STARTTLS when {@code starttls} is set. */
public class SmtpMailer implements Mailer {
    private final JavaMailSenderImpl sender = new JavaMailSenderImpl();
    private final String from;

    public SmtpMailer(MailProperties props) {
        this.from = props.from();
        sender.setHost(props.smtpHost());
        sender.setPort(props.smtpPort());
        if (props.smtpUsername() != null && !props.smtpUsername().isBlank()) {
            sender.setUsername(props.smtpUsername());
            sender.setPassword(props.smtpPassword());
        }
        Properties p = sender.getJavaMailProperties();
        p.put("mail.smtp.auth", Boolean.toString(props.smtpUsername() != null && !props.smtpUsername().isBlank()));
        p.put("mail.smtp.starttls.enable", Boolean.toString(props.smtpStarttls()));
        p.put("mail.smtp.starttls.required", Boolean.toString(props.smtpStarttls()));
        p.put("mail.smtp.connectiontimeout", "5000");
        p.put("mail.smtp.timeout", "10000");
        p.put("mail.smtp.writetimeout", "10000");
    }

    @Override
    public void send(String to, String subject, String body) {
        SimpleMailMessage m = new SimpleMailMessage();
        m.setFrom(from);
        m.setTo(to);
        m.setSubject(subject);
        m.setText(body);
        sender.send(m);
    }
}
