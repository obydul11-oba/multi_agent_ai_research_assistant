package ai.researchworkspace.user.domain;

import ai.researchworkspace.common.domain.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Known user preference keys (blueprint Ch.8.2 "User preferences": citation style, language level, answer length).
 * Applied to presentation only. Unknown keys and values are rejected (Ch.20.3 PATCH /auth/me "Known preference keys
 * only"). A {@code null} value removes the key.
 */
public final class Preferences {
    public static final Map<String, Set<String>> ALLOWED = Map.of(
            "citationStyle", Set.of("apa", "ieee", "harvard", "mla", "chicago"),
            "languageLevel", Set.of("simple", "standard", "expert"),
            "answerLength", Set.of("short", "medium", "long"));

    /** Returns {@code current} with {@code patch} applied, or throws 400 VALIDATION_FAILED. */
    public static Map<String, Object> merge(Map<String, Object> current, Map<String, Object> patch) {
        Map<String, Object> result = new LinkedHashMap<>(current == null ? Map.of() : current);
        if (patch == null) {
            return result;
        }
        for (Map.Entry<String, Object> e : patch.entrySet()) {
            Set<String> allowed = ALLOWED.get(e.getKey());
            if (allowed == null) {
                throw ApiException.badRequest("preferences." + e.getKey() + " is not a known preference");
            }
            if (e.getValue() == null) {
                result.remove(e.getKey());
            } else if (e.getValue() instanceof String s && allowed.contains(s)) {
                result.put(e.getKey(), s);
            } else {
                throw ApiException.badRequest("preferences." + e.getKey() + " must be one of " + allowed);
            }
        }
        return result;
    }

    private Preferences() {}
}
