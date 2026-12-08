import type { Passage } from "@/lib/api-client/types";
import { datasets, FLAG_TEXT, hypotheses, methodology, researchQuestions, review, statistics, writing,
         type Payload } from "./payload";

/**
 * The result as Markdown for export (Ch.21.2 #11). UNVERIFIED claims are left out unless asked for (Ch.21.8), and
 * every cited passage is given with its document and page so a reader can check it.
 */
export function exportMarkdown(title: string, payload: Payload, passages: Map<string, Passage>,
                               includeUnverified: boolean, schemaId = ""): string {
  const lines: string[] = [`# ${title}`, ""];
  if (payload.summary) lines.push("## Summary", "", payload.summary, "");
  lines.push(...agentSections(schemaId, payload.raw));
  const claims = payload.claims.filter((c) => includeUnverified || c.finding_type !== "UNVERIFIED");
  const left = payload.claims.length - claims.length;
  if (claims.length > 0) {
    lines.push("## Claims", "");
    for (const c of claims) {
      lines.push(`- **${label(c.finding_type)}:** ${c.statement}`);
      for (const e of c.evidence) {
        const p = passages.get(e.chunk_id);
        const where = p ? `${p.filename ?? "document"}, p. ${p.pageStart}${p.section ? `, ${p.section}` : ""}` : "passage";
        lines.push(`  - ${where}${e.quote ? `: “${e.quote}”` : ""}`);
      }
    }
    lines.push("");
  }
  if (left > 0) lines.push(`_${left} unverified ${left === 1 ? "claim was" : "claims were"} left out._`, "");
  if (payload.limitations.length > 0) {
    lines.push("## Limitations", "", ...payload.limitations.map((l) => `- ${l}`), "");
  }
  lines.push("_Exported from the research workspace. Claim types are automatic checks, not proof of correctness._");
  return lines.join("\n");
}

/** The agent's own sections, for formats where the claims alone do not carry the result (Ch.12.6-12.7). */
function agentSections(schemaId: string, raw: Record<string, unknown>): string[] {
  const out: string[] = [];
  if (schemaId === "question-hypothesis/1") {
    const qs = researchQuestions(raw);
    if (qs.length) out.push("## Research questions", "", ...qs.map((q) => `- ${q.question}`), "");
    const hs = hypotheses(raw);
    if (hs.length) {
      out.push("## Hypotheses", "", "_Proposals to be tested, not findings._", "");
      hs.forEach((h, i) => {
        out.push(`${i + 1}. ${h.statement}`,
                 `   - Variables: independent ${h.independent.join(", ") || "–"}; dependent ${h.dependent.join(", ") || "–"}`
                 + (h.control.length ? `; controls ${h.control.join(", ")}` : ""));
        if (h.null_hypothesis) out.push(`   - Null form: ${h.null_hypothesis}`);
        if (h.falsification_test) out.push(`   - Falsified if: ${h.falsification_test}`);
        for (const f of h.flags) out.push(`   - Platform check: ${FLAG_TEXT[f] ?? f}`);
      });
      out.push("");
    }
  }
  if (schemaId === "methodology/1") {
    const m = methodology(raw);
    if (m.recommended) out.push("## Recommended design", "", `**${m.recommended.design}** (${m.recommended.approach ?? ""})`,
                                "", m.recommended.rationale ?? "", "");
    if (m.alternatives.length) {
      out.push("## Alternatives", "", ...m.alternatives.map((a) => `- **${a.design}** (${a.approach ?? ""}): ${a.trade_offs ?? ""}`), "");
    }
    if (m.procedure.length) out.push("## Procedure", "", ...m.procedure.map((p, i) => `${i + 1}. ${p}`), "");
    if (m.evaluation) out.push("## Evaluation", "", m.evaluation, "");
    if (m.threats.length) out.push("## Threats to validity", "", ...m.threats.map((t) => `- ${t.threat}: ${t.mitigation ?? "–"}`), "");
    if (m.ethicsLikely || m.ethicsNotes.length) {
      out.push("## Ethics", "", m.ethicsLikely ? "**Ethics approval is likely to be needed.**" : "", ...m.ethicsNotes.map((n) => `- ${n}`), "");
    }
  }
  if (schemaId === "dataset-discovery/1") {
    const ds = datasets(raw);
    out.push("## Datasets", "", "_Licence and access are copied from the repository records; not legal advice._", "");
    if (ds.length) {
      out.push("| Dataset | Repository | Licence | Access | Size | Modality |", "|---|---|---|---|---|---|",
               ...ds.map((d) => `| ${cell(d.url ? `[${d.name}](${d.url})` : d.name)} | ${cell(`${d.repository}: ${d.identifier}`)} | `
                 + `${cell(d.licence)} | ${cell(d.access)} | ${cell(d.size)} | ${cell(d.modality)} |`), "");
      for (const d of ds) {
        out.push(`**${d.name}**: ${d.suitability ?? ""}`, ...d.constraintNotes.map((n) => `- ${n}`), "");
      }
    }
    if (typeof raw.comparison === "string") out.push("## Comparison", "", raw.comparison, "");
  }
  if (schemaId === "statistical-analysis/1") {
    const s = statistics(raw);
    if (s.test) out.push("## Recommended test", "", `**${s.test}**: ${s.rationale ?? ""}`, "");
    if (s.assumptions.length) {
      out.push("| Assumption | Status | Checked by |", "|---|---|---|",
               ...s.assumptions.map((a) => `| ${cell(a.assumption)} | ${a.status} | ${cell(a.evidence ?? "–")} |`), "");
    }
    if (s.results.length) {
      out.push("## Computed results", "", "_Every number below was computed by the platform's statistics tool._", "",
               ...s.results.map((r) => `- **${r.function}** (${r.callId}): \`${JSON.stringify(r.result)}\``), "");
    }
    if (s.interpretation) out.push("## Interpretation", "", s.interpretation, "");
    if (s.multipleComparisons) out.push(`_Multiple comparisons: ${s.multipleComparisons}_`, "");
  }
  if (schemaId === "academic-writing/1") {
    const w = writing(raw);
    if (w.disclosure) out.push(`> ${w.disclosure}`, "");
    out.push("## Text", "", w.text, "");
    if (w.needsSource.length) out.push("## Needs a source", "", ...w.needsSource.map((x) => `- ${x}`), "");
    if (w.changes.length) out.push("## What changed and why", "", ...w.changes.map((x) => `- ${x}`), "");
    if (w.references.length) out.push("## References", "", ...w.references.map((x) => `- ${x}`), "");
    if (w.preservation.length) out.push("## Meaning check", "", ...w.preservation.map((x) => `- ${x}`), "");
  }
  if (schemaId === "critical-reviewer/1") {
    const r = review(raw);
    out.push("_Feedback, not a peer-review decision._", "");
    if (r.strengths.length) out.push("## Strengths", "", ...r.strengths.map((x) => `- ${x}`), "");
    out.push("## Issues", "");
    r.issues.forEach((i, n) => {
      const where = [i.page ? `p. ${i.page}` : null, i.section].filter(Boolean).join(", ");
      out.push(`${n + 1}. **${i.severity}** (${i.category.toLowerCase()})${where ? ` at ${where}` : ""}: ${i.explanation}`,
               `   > ${cell(i.quote)}`, `   - Suggestion: ${i.suggestion}`);
    });
    out.push("");
    if (r.unsupported.length) {
      out.push("## Unsupported claims", "",
               ...r.unsupported.map((c) => `- "${cell(c.quote)}"${c.page ? ` (p. ${c.page})` : ""}: ${c.reason}`), "");
    }
    if (r.citations.length) {
      out.push("## Citation checks", "", "| Reference | DOI | Status | Checked by |", "|---|---|---|---|",
               ...r.citations.map((c) => `| ${cell(c.reference)} | ${cell(c.doi ?? "–")} | ${c.status} | ${c.checkedBy} |`), "");
    }
  }
  return out;
}

const cell = (s: string) => s.replace(/\|/g, "\\|").replace(/\s+/g, " ").trim();

function label(type: string): string {
  return { SUPPORTED: "Supported", INTERPRETATION: "AI interpretation", HYPOTHESIS: "Hypothesis",
           UNVERIFIED: "Unverified" }[type] ?? type;
}
