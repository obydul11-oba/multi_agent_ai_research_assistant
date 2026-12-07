package ai.researchworkspace.knowledge.domain;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Normalised title used to spot the same work under small spelling differences ({@code project_sources
 * .title_fingerprint}, Ch.17.4): accents removed, lower case, letters and digits only, single spaces.
 */
public final class TitleFingerprint {
    public static String of(String title) {
        String t = Normalizer.normalize(title == null ? "" : title, Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{Nd}]+", " ")
                .strip();
        return t;
    }

    private TitleFingerprint() {}
}
