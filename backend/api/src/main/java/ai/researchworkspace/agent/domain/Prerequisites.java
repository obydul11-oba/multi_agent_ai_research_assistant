package ai.researchworkspace.agent.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Evaluates an agent version's prerequisites (blueprint Ch.9.3, Ch.12; shape extended by deviation D12) against
 * facts about a project. Pure logic, shared by execution start (U06) and the recommendation engine (U08).
 */
public final class Prerequisites {

    /** What a project currently has, as far as prerequisites are concerned. */
    public record ProjectFacts(long readyDocuments, long approvedFindings, boolean researchTopicSet, long dataFiles) {}

    /** A prerequisite that is not met. */
    public record Missing(String type, int minimum, String severity, String capability, String note) {}

    private Prerequisites() {}

    /** Every prerequisite that is not met (each with its severity), in manifest order. */
    public static List<Missing> missing(List<Map<String, Object>> prerequisites, ProjectFacts facts) {
        List<Missing> out = new ArrayList<>();
        for (Map<String, Object> p : prerequisites) {
            if (!satisfied(p, facts)) {
                out.add(new Missing(str(p.get("type")), minimum(p), str(p.get("severity")),
                        str(p.get("capability")), str(p.get("note"))));
            }
        }
        return out;
    }

    /**
     * Prerequisites that block an execution start: REQUIRED and unconditional. A prerequisite tied to a capability
     * applies only when that capability is requested, which the recommendation engine knows (U08), not the start call.
     */
    public static List<Missing> blocking(List<Map<String, Object>> prerequisites, ProjectFacts facts) {
        return missing(prerequisites, facts).stream()
                .filter(m -> "REQUIRED".equals(m.severity()) && m.capability() == null)
                .toList();
    }

    @SuppressWarnings("unchecked")
    static boolean satisfied(Map<String, Object> p, ProjectFacts facts) {
        if (holds(str(p.get("type")), minimum(p), facts)) {
            return true;
        }
        Object anyOf = p.get("anyOf");
        if (anyOf instanceof List<?> alternatives) {
            for (Object alt : alternatives) {
                if (alt instanceof Map<?, ?> m) {
                    var a = (Map<String, Object>) m;
                    if (holds(str(a.get("type")), minimum(a), facts)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static boolean holds(String type, int minimum, ProjectFacts f) {
        if (type == null) {
            return true;
        }
        return switch (type) {
            case "READY_DOCUMENTS" -> f.readyDocuments() >= minimum;
            case "APPROVED_FINDINGS" -> f.approvedFindings() >= minimum;
            case "RESEARCH_TOPIC" -> f.researchTopicSet();
            case "DATA_FILE" -> f.dataFiles() >= minimum;
            default -> false;   // unknown types cannot be published (vocabulary check), so this is defensive
        };
    }

    private static int minimum(Map<String, Object> p) {
        return p.get("minimum") instanceof Number n ? n.intValue() : 1;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
