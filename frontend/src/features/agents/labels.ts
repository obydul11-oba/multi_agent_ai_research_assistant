import type { Prerequisite } from "@/lib/api-client/types";

const plural = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

/** A prerequisite in words (Ch.9.3): what the project must have before the agent can run. */
export function prerequisiteText(p: Prerequisite): string {
  const n = p.minimum ?? 1;
  const base = (() => {
    switch (p.type) {
      case "READY_DOCUMENTS": return `At least ${plural(n, "ready document")}`;
      case "APPROVED_FINDINGS": return `At least ${plural(n, "approved finding")}`;
      case "RESEARCH_TOPIC": return "A research topic on the project";
      case "DATA_FILE": return `At least ${plural(n, "data file")}`;
      default: return p.type ?? "Unknown requirement";
    }
  })();
  const when = p.capability ? ` (only to ${p.capability})` : "";
  return base + when;
}

/** REQUIRED blocks a start; the rest are advice. */
export function isBlocking(p: Prerequisite): boolean {
  return p.severity === "REQUIRED" && !p.capability;
}
