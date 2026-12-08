import type { Passage } from "@/lib/api-client/types";
import type { Payload } from "./payload";

/**
 * The result as Markdown for export (Ch.21.2 #11). UNVERIFIED claims are left out unless asked for (Ch.21.8), and
 * every cited passage is given with its document and page so a reader can check it.
 */
export function exportMarkdown(title: string, payload: Payload, passages: Map<string, Passage>,
                               includeUnverified: boolean): string {
  const lines: string[] = [`# ${title}`, ""];
  if (payload.summary) lines.push("## Summary", "", payload.summary, "");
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

function label(type: string): string {
  return { SUPPORTED: "Supported", INTERPRETATION: "AI interpretation", HYPOTHESIS: "Hypothesis",
           UNVERIFIED: "Unverified" }[type] ?? type;
}
