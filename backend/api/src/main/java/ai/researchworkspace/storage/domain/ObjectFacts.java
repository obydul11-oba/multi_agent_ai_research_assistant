package ai.researchworkspace.storage.domain;

import java.util.Arrays;

/**
 * What the Core measured by reading a stored object end to end: its size, SHA-256 (lower-case hex) and first bytes.
 * Never trusted from the client: the completion step compares these with what was registered (Ch.15.3 step 3).
 */
public record ObjectFacts(long sizeBytes, String sha256, byte[] head) {
    public static final int HEAD_BYTES = 8;

    public ObjectFacts {
        head = head.clone();
    }

    public boolean startsWith(byte[] magic) {
        return head.length >= magic.length && Arrays.equals(Arrays.copyOf(head, magic.length), magic);
    }

    @Override
    public byte[] head() {
        return head.clone();
    }
}
