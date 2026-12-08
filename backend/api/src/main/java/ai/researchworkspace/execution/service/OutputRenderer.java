package ai.researchworkspace.execution.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Plain Markdown rendering of an output, stored as {@code execution_outputs.rendered_markdown} for export and for
 * the conversation: the common {@code AgentOutput} part (summary, claims, limitations) and, when present, the
 * Literature Review parts (Ch.12.4: per-paper summaries, comparison matrix, common findings, disagreements; D57).
 * Interactive agent-specific views are rendered by the web client from the payload by schema id (Ch.9.4).
 */
final class OutputRenderer {
    private OutputRenderer() {}

    static String markdown(Map<String, Object> payload) {
        return markdown(payload, Map.of());
    }

    /** @param titles document id → title, used to name matrix rows and paper summaries */
    static String markdown(Map<String, Object> payload, Map<UUID, String> titles) {
        StringBuilder md = new StringBuilder();
        md.append("## Summary\n\n").append(text(payload.get("summary"))).append("\n");
        if (payload.get("paper_summaries") instanceof List<?> papers && !papers.isEmpty()) {
            md.append("\n## Papers\n\n");
            for (Object o : papers) {
                if (o instanceof Map<?, ?> p) {
                    md.append("- **").append(name(p.get("document_id"), titles)).append("**: ")
                            .append(text(p.get("summary"))).append("\n");
                }
            }
        }
        if (payload.get("matrix") instanceof List<?> rows && !rows.isEmpty()) {
            List<String> dimensions = dimensions(rows);
            if (!dimensions.isEmpty()) {
                md.append("\n## Comparison matrix\n\n| Document |");
                dimensions.forEach(d -> md.append(' ').append(cell(d)).append(" |"));
                md.append("\n|---|").append("---|".repeat(dimensions.size())).append("\n");
                for (Object o : rows) {
                    if (o instanceof Map<?, ?> row) {
                        md.append("| ").append(cell(name(row.get("document_id"), titles))).append(" |");
                        for (String d : dimensions) {
                            md.append(' ').append(cell(value(row, d))).append(" |");
                        }
                        md.append("\n");
                    }
                }
            }
        }
        list(md, "Common findings", payload.get("common_findings"));
        if (payload.get("disagreements") instanceof List<?> dis && !dis.isEmpty()) {
            md.append("\n## Disagreements\n\n");
            for (Object o : dis) {
                if (o instanceof Map<?, ?> d) {
                    md.append("- **").append(text(d.get("topic"))).append("**");
                    if (d.get("positions") instanceof List<?> positions) {
                        positions.forEach(p -> md.append("\n  - ").append(text(p)));
                    }
                    md.append("\n");
                }
            }
        }
        if (payload.get("gaps") instanceof List<?> gaps && !gaps.isEmpty()) {
            md.append("\n## Research gaps\n\n");
            for (Object o : gaps) {
                if (o instanceof Map<?, ?> g) {
                    int n = g.get("supporting") instanceof List<?> sup ? sup.size() : 0;
                    int c = g.get("counter_evidence") instanceof List<?> ce ? ce.size() : 0;
                    md.append("- **").append(text(g.get("title"))).append("** (")
                            .append(text(g.get("label"))).append(", ").append(text(g.get("gap_type"))).append(")")
                            .append(n > 0 ? " _(" + n + " supporting quote" + (n == 1 ? "" : "s") + ")_" : "")
                            .append(c > 0 ? " _(" + c + " counter-evidence)_" : "").append("\n  ")
                            .append(text(g.get("description"))).append("\n  _").append(text(g.get("coverage")))
                            .append("_\n");
                    if (g.get("suggested_direction") instanceof String dir && !dir.isBlank()) {
                        md.append("  Suggested direction: ").append(dir).append("\n");
                    }
                }
            }
        }
        if (payload.get("claims") instanceof List<?> claims && !claims.isEmpty()) {
            md.append("\n## Claims\n\n");
            for (Object o : claims) {
                if (o instanceof Map<?, ?> c) {
                    int n = c.get("evidence") instanceof List<?> ev ? ev.size() : 0;
                    md.append("- **").append(text(c.get("finding_type"))).append("** ")
                            .append(text(c.get("statement")))
                            .append(n > 0 ? " _(" + n + " source" + (n == 1 ? "" : "s") + ")_" : "")
                            .append("\n");
                }
            }
        }
        list(md, "Limitations", payload.get("limitations"));
        return md.toString();
    }

    /** Document ids named by the output's matrix and paper summaries, to look their titles up. */
    static List<UUID> documentIds(Map<String, Object> payload) {
        java.util.LinkedHashSet<UUID> ids = new java.util.LinkedHashSet<>();
        for (String key : List.of("matrix", "paper_summaries")) {
            if (payload.get(key) instanceof List<?> items) {
                for (Object o : items) {
                    if (o instanceof Map<?, ?> m && m.get("document_id") != null) {
                        try {
                            ids.add(UUID.fromString(m.get("document_id").toString()));
                        } catch (IllegalArgumentException ignored) {
                            // not a document id: shown as written
                        }
                    }
                }
            }
        }
        return List.copyOf(ids);
    }

    private static List<String> dimensions(List<?> rows) {
        java.util.LinkedHashSet<String> dims = new java.util.LinkedHashSet<>();
        for (Object o : rows) {
            if (o instanceof Map<?, ?> row && row.get("cells") instanceof List<?> cells) {
                cells.forEach(c -> {
                    if (c instanceof Map<?, ?> cell && cell.get("dimension") != null) {
                        dims.add(cell.get("dimension").toString());
                    }
                });
            }
        }
        return List.copyOf(dims);
    }

    private static String value(Map<?, ?> row, String dimension) {
        if (row.get("cells") instanceof List<?> cells) {
            for (Object c : cells) {
                if (c instanceof Map<?, ?> cell && dimension.equals(text(cell.get("dimension")))) {
                    return text(cell.get("value"));
                }
            }
        }
        return "";
    }

    private static String name(Object documentId, Map<UUID, String> titles) {
        String id = text(documentId);
        try {
            String title = titles.get(UUID.fromString(id));
            return title == null ? id : title;
        } catch (IllegalArgumentException e) {
            return id;
        }
    }

    private static void list(StringBuilder md, String heading, Object items) {
        if (items instanceof List<?> l && !l.isEmpty()) {
            md.append("\n## ").append(heading).append("\n\n");
            l.forEach(x -> md.append("- ").append(text(x)).append("\n"));
        }
    }

    /** A Markdown table cell: one line, pipes escaped. */
    private static String cell(String s) {
        return s.replace("\\", "\\\\").replace("|", "\\|").replaceAll("\\s+", " ").strip();
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString();
    }
}
