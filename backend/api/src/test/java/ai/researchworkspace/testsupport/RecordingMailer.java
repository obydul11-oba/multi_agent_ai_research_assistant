package ai.researchworkspace.testsupport;

import ai.researchworkspace.common.service.Mailer;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Test double: keeps every message; {@link #lastLink} finds the newest link sent to an address. */
public class RecordingMailer implements Mailer {
    public record Mail(String to, String subject, String body) {}

    private static final Pattern TOKEN = Pattern.compile("[?&]token=([A-Za-z0-9_-]+)");
    private final List<Mail> sent = new CopyOnWriteArrayList<>();

    @Override
    public void send(String to, String subject, String body) {
        sent.add(new Mail(to, subject, body));
    }

    public List<Mail> to(String address) {
        return sent.stream().filter(m -> m.to().equalsIgnoreCase(address)).toList();
    }

    /** The token of the newest link to {@code address} whose path contains {@code path}. */
    public Optional<String> lastToken(String address, String path) {
        List<Mail> mails = to(address);
        for (int i = mails.size() - 1; i >= 0; i--) {
            if (mails.get(i).body().contains(path)) {
                Matcher m = TOKEN.matcher(mails.get(i).body());
                if (m.find()) {
                    return Optional.of(m.group(1));
                }
            }
        }
        return Optional.empty();
    }
}
