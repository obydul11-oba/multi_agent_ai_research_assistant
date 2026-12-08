package ai.researchworkspace.execution.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Plain Markdown rendering of an output, stored as {@code execution_outputs.rendered_markdown} for export and for
 * the conversation: the common {@code AgentOutput} part (summary, claims, limitations) and, when present, the
 * Literature Review parts (Ch.12.4: per-paper summaries, comparison matrix, common findings, disagreements; D57),
 * research gaps (Ch.12.5), questions and hypotheses (Ch.12.6), the methodology (Ch.12.7), datasets (Ch.12.8) and
 * statistics (Ch.12.9).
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
        questionsAndHypotheses(md, payload);
        methodology(md, payload);
        datasets(md, payload);
        statistics(md, payload);
        writing(md, payload);
        review(md, payload);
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

    /** Ch.12.6: questions with their assessments, objectives, hypotheses with variables, null form, test and flags. */
    private static void questionsAndHypotheses(StringBuilder md, Map<String, Object> payload) {
        if (payload.get("questions") instanceof List<?> questions && !questions.isEmpty()) {
            md.append("\n## Research questions\n\n");
            for (Object o : questions) {
                if (o instanceof Map<?, ?> q) {
                    md.append("- ").append(text(q.get("question"))).append("\n  Clarity: ")
                            .append(text(q.get("clarity_assessment"))).append(" Scope: ")
                            .append(text(q.get("scope_assessment"))).append("\n");
                }
            }
        }
        list(md, "Objectives", payload.get("objectives"));
        if (payload.get("hypotheses") instanceof List<?> hypotheses && !hypotheses.isEmpty()) {
            md.append("\n## Hypotheses\n\n_Proposals to be tested, not findings._\n\n");
            int n = 0;
            for (Object o : hypotheses) {
                if (o instanceof Map<?, ?> h) {
                    md.append(++n).append(". ").append(text(h.get("statement")))
                            .append("\n   - Independent: ").append(joined(h.get("independent_variables")))
                            .append("; dependent: ").append(joined(h.get("dependent_variables")))
                            .append("; controls: ").append(joined(h.get("control_variables")))
                            .append("\n   - Direction: ").append(text(h.get("direction")))
                            .append("\n   - Null form: ").append(text(h.get("null_hypothesis")))
                            .append("\n   - Falsified if: ").append(text(h.get("falsification_test"))).append("\n");
                    if (h.get("flags") instanceof List<?> flags && !flags.isEmpty()) {
                        md.append("   - Platform checks: ").append(joined(flags)).append("\n");
                    }
                }
            }
        }
        list(md, "Assumptions", payload.get("assumptions"));
    }

    /** Ch.12.7: recommended design, alternatives with trade-offs, procedure, evaluation, threats and ethics. */
    private static void methodology(StringBuilder md, Map<String, Object> payload) {
        if (!(payload.get("recommended_design") instanceof Map<?, ?> rec)) {
            return;
        }
        md.append("\n## Recommended design\n\n**").append(text(rec.get("design"))).append("** (")
                .append(text(rec.get("approach"))).append(")\n\n").append(text(rec.get("rationale"))).append("\n");
        if (payload.get("alternatives") instanceof List<?> alternatives && !alternatives.isEmpty()) {
            md.append("\n## Alternatives\n\n");
            for (Object o : alternatives) {
                if (o instanceof Map<?, ?> a) {
                    md.append("- **").append(text(a.get("design"))).append("** (").append(text(a.get("approach")))
                            .append("): ").append(text(a.get("trade_offs"))).append("\n");
                }
            }
        }
        if (payload.get("framework") instanceof String f && !f.isBlank()) {
            md.append("\n## Framework\n\n").append(f).append("\n");
        }
        if (payload.get("procedure") instanceof List<?> steps && !steps.isEmpty()) {
            md.append("\n## Procedure\n\n");
            int n = 0;
            for (Object step : steps) {
                md.append(++n).append(". ").append(text(step)).append("\n");
            }
        }
        if (payload.get("evaluation_strategy") instanceof String e && !e.isBlank()) {
            md.append("\n## Evaluation\n\n").append(e).append("\n");
        }
        if (payload.get("validity_threats") instanceof List<?> threats && !threats.isEmpty()) {
            md.append("\n## Threats to validity\n\n");
            for (Object o : threats) {
                if (o instanceof Map<?, ?> t) {
                    md.append("- ").append(text(t.get("threat"))).append(": ").append(text(t.get("mitigation")))
                            .append("\n");
                }
            }
        }
        boolean ethics = Boolean.TRUE.equals(payload.get("ethics_review_likely"));
        List<?> notes = payload.get("ethics_notes") instanceof List<?> l ? l : List.of();
        if (ethics || !notes.isEmpty()) {
            md.append("\n## Ethics\n\n");
            if (ethics) {
                md.append("**Ethics approval is likely to be needed.**\n\n");
            }
            notes.forEach(x -> md.append("- ").append(text(x)).append("\n"));
        }
    }

    /** Ch.12.8: candidate datasets with the record's licence, access, size and modality, and the comparison. */
    private static void datasets(StringBuilder md, Map<String, Object> payload) {
        if (!(payload.get("datasets") instanceof List<?> rows) || !payload.containsKey("comparison")) {
            return;
        }
        md.append("\n## Datasets\n\n_Licence and access are copied from the repository records; not legal advice._\n\n");
        if (!rows.isEmpty()) {
            md.append("| Dataset | Repository | Licence | Access | Size | Modality |\n|---|---|---|---|---|---|\n");
            for (Object o : rows) {
                if (o instanceof Map<?, ?> d) {
                    String name = d.get("url") instanceof String u && !u.isBlank()
                            ? "[" + cell(text(d.get("name"))) + "](" + u.replace(")", "%29") + ")"
                            : cell(text(d.get("name")));
                    md.append("| ").append(name).append(" | ").append(cell(text(d.get("repository")))).append(": ")
                            .append(cell(text(d.get("identifier")))).append(" | ")
                            .append(cell(text(d.get("licence")))).append(" | ")
                            .append(cell(text(d.get("access_conditions")))).append(" | ")
                            .append(cell(text(d.get("size")))).append(" | ")
                            .append(cell(text(d.get("modality")))).append(" |\n");
                }
            }
            for (Object o : rows) {
                if (o instanceof Map<?, ?> d) {
                    md.append("\n**").append(text(d.get("name"))).append("**: ").append(text(d.get("suitability")))
                            .append("\n");
                    if (d.get("constraint_notes") instanceof List<?> cn) {
                        cn.forEach(x -> md.append("- ").append(text(x)).append("\n"));
                    }
                }
            }
        }
        md.append("\n## Comparison\n\n").append(text(payload.get("comparison"))).append("\n");
    }

    /** Ch.12.9: the recommended test, its assumption checks, the tool-computed results and the interpretation. */
    private static void statistics(StringBuilder md, Map<String, Object> payload) {
        if (!(payload.get("test_recommendation") instanceof Map<?, ?> rec)) {
            return;
        }
        md.append("\n## Recommended test\n\n**").append(text(rec.get("test"))).append("**: ")
                .append(text(rec.get("rationale"))).append("\n");
        if (rec.get("assumptions") instanceof List<?> as && !as.isEmpty()) {
            md.append("\n| Assumption | Status | Checked by |\n|---|---|---|\n");
            for (Object o : as) {
                if (o instanceof Map<?, ?> a) {
                    md.append("| ").append(cell(text(a.get("assumption")))).append(" | ")
                            .append(cell(text(a.get("status")))).append(" | ")
                            .append(cell(text(a.get("evidence")))).append(" |\n");
                }
            }
        }
        if (rec.get("alternatives") instanceof List<?> alt && !alt.isEmpty()) {
            md.append("\nAlternatives: ").append(joined(alt)).append("\n");
        }
        if (payload.get("computed_results") instanceof List<?> results && !results.isEmpty()) {
            md.append("\n## Computed results\n\n_Every number below was computed by statistical_compute._\n\n");
            for (Object o : results) {
                if (o instanceof Map<?, ?> r) {
                    md.append("- **").append(text(r.get("function"))).append("** (").append(text(r.get("tool_call_id")))
                            .append("): `").append(text(r.get("result")).replace("`", "'")).append("`\n");
                    if (r.get("warnings") instanceof List<?> w && !w.isEmpty()) {
                        md.append("  Warnings: ").append(joined(w)).append("\n");
                    }
                }
            }
        }
        md.append("\n## Interpretation\n\n").append(text(payload.get("interpretation"))).append("\n");
        if (payload.get("multiple_comparisons_note") instanceof String note && !note.isBlank()) {
            md.append("\n_Multiple comparisons: ").append(note).append("_\n");
        }
        if (payload.get("chart_spec") instanceof Map<?, ?> chart) {
            md.append("\n_A chart was produced (").append(text(chart.get("title")).isBlank() ? "Vega-Lite"
                    : text(chart.get("title"))).append("); open the result in the workspace to view it._\n");
        }
    }

    /** Ch.12.10: the text with its [needs source] marks, the disclosure, changes, citation keys and references. */
    private static void writing(StringBuilder md, Map<String, Object> payload) {
        if (!(payload.get("text") instanceof String body) || !payload.containsKey("citation_map")) {
            return;
        }
        if (payload.get("disclosure") instanceof String d && !d.isBlank()) {
            md.append("\n> ").append(d).append("\n");
        }
        md.append("\n## Text\n\n").append(body.strip()).append("\n");
        list(md, "Changes", payload.get("change_rationale"));
        list(md, "Needs a source", payload.get("needs_source"));
        if (payload.get("citation_map") instanceof List<?> map && !map.isEmpty()) {
            md.append("\n## Citations\n\n| Key | Source |\n|---|---|\n");
            for (Object o : map) {
                if (o instanceof Map<?, ?> c) {
                    md.append("| ").append(cell(text(c.get("marker")))).append(" | ")
                            .append(cell(text(c.get("label")))).append(" |\n");
                }
            }
        }
        list(md, "References", payload.get("references"));
        list(md, "Meaning check", payload.get("preservation_notes"));
    }

    /** Ch.12.11: issues with severity and location, unsupported claims and the citation check table. */
    private static void review(StringBuilder md, Map<String, Object> payload) {
        if (!(payload.get("issues") instanceof List<?> issues) || !payload.containsKey("citation_checks")) {
            return;
        }
        list(md, "Strengths", payload.get("strengths"));
        md.append("\n## Issues\n\n");
        if (issues.isEmpty()) {
            md.append("No issue was found at a located position.\n");
        }
        int n = 0;
        for (Object o : issues) {
            if (o instanceof Map<?, ?> i) {
                Map<?, ?> loc = i.get("location") instanceof Map<?, ?> l ? l : Map.of();
                String where = (loc.get("page") != null ? "p. " + loc.get("page") : "")
                        + (loc.get("section") != null ? (loc.get("page") != null ? ", " : "") + loc.get("section") : "");
                md.append(++n).append(". **").append(text(i.get("severity"))).append("** (")
                        .append(text(i.get("category")).toLowerCase(java.util.Locale.ROOT)).append(")")
                        .append(where.isEmpty() ? "" : " at " + where).append(": ").append(text(i.get("explanation")))
                        .append("\n   > ").append(cell(text(loc.get("quote"))))
                        .append("\n   - Suggestion: ").append(text(i.get("suggestion"))).append("\n");
                if (i.get("flags") instanceof List<?> flags && !flags.isEmpty()) {
                    md.append("   - Platform checks: ").append(joined(flags)).append("\n");
                }
            }
        }
        if (payload.get("unsupported_claims") instanceof List<?> claims && !claims.isEmpty()) {
            md.append("\n## Unsupported claims\n\n");
            for (Object o : claims) {
                if (o instanceof Map<?, ?> c) {
                    md.append("- \"").append(cell(text(c.get("quote")))).append("\"")
                            .append(c.get("page") != null ? " (p. " + c.get("page") + ")" : "").append(": ")
                            .append(text(c.get("reason"))).append("\n");
                }
            }
        }
        if (payload.get("citation_checks") instanceof List<?> checks && !checks.isEmpty()) {
            md.append("\n## Citation checks\n\n| Reference | DOI | Status | Checked by |\n|---|---|---|---|\n");
            for (Object o : checks) {
                if (o instanceof Map<?, ?> c) {
                    md.append("| ").append(cell(text(c.get("reference")))).append(" | ")
                            .append(cell(text(c.get("doi")))).append(" | ").append(cell(text(c.get("status"))))
                            .append(" | ").append(cell(text(c.get("checked_by")))).append(" |\n");
                }
            }
        }
    }

    private static String joined(Object items) {
        if (items instanceof List<?> l && !l.isEmpty()) {
            return String.join(", ", l.stream().map(OutputRenderer::text).toList());
        }
        return "none";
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
