package ai.researchworkspace.knowledge.domain;

import java.util.List;

/**
 * Claim classification (blueprint Ch.24.2), applied by the Core to every proposed finding whatever the runtime sent:
 * <ul>
 *   <li>SUPPORTED needs a located quote; without one it becomes UNVERIFIED.</li>
 *   <li>CONTRADICTS on located evidence makes SUPPORTED and INTERPRETATION UNVERIFIED and raises a contradiction flag
 *       (a HYPOTHESIS keeps its type, flagged).</li>
 *   <li>For SUPPORTED: a SUPPORTS verdict keeps it; otherwise PARTIAL downgrades to INTERPRETATION and NOT_ADDRESSED
 *       to UNVERIFIED. Evidence that was never checked (UNCHECKED) does not downgrade.</li>
 * </ul>
 */
public final class ClaimRules {

    /** @param reason why the type changed, or null when it did not */
    public record Outcome(String findingType, boolean contradiction, String reason) {}

    /** @param verdicts the support verdicts of the claim's <em>located</em> evidence */
    public static Outcome classify(String findingType, boolean anyLocated, List<String> verdicts) {
        boolean contradicted = verdicts.contains("CONTRADICTS");
        if (contradicted) {
            if (Finding.HYPOTHESIS.equals(findingType) || Finding.UNVERIFIED.equals(findingType)) {
                return new Outcome(findingType, true, null);
            }
            return new Outcome(Finding.UNVERIFIED, true, "CONTRADICTED");
        }
        if (!Finding.SUPPORTED.equals(findingType)) {
            return new Outcome(findingType, false, null);
        }
        if (!anyLocated) {
            return new Outcome(Finding.UNVERIFIED, false, "QUOTE_NOT_LOCATED");
        }
        if (verdicts.contains("SUPPORTS") || verdicts.stream().allMatch(Evidence.UNCHECKED::equals)) {
            return new Outcome(Finding.SUPPORTED, false, null);
        }
        if (verdicts.contains("PARTIAL")) {
            return new Outcome(Finding.INTERPRETATION, false, "PARTIAL_SUPPORT");
        }
        return new Outcome(Finding.UNVERIFIED, false, "NOT_ADDRESSED");
    }

    /** Whitespace-collapsed, case-folded text: how a quote is located in its chunk (same rule as the runtime). */
    public static String normalise(String text) {
        return String.join(" ", text.strip().split("\\s+")).toLowerCase(java.util.Locale.ROOT);
    }

    private ClaimRules() {}
}
