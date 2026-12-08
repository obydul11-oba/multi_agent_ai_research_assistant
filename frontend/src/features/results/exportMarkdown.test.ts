import { describe, expect, it } from "vitest";
import type { Passage } from "@/lib/api-client/types";
import { exportMarkdown } from "./exportMarkdown";
import { readPayload } from "./payload";

const payload = readPayload({
  summary: "Two studies agree.",
  claims: [
    { statement: "Yield rose by 12%.", finding_type: "SUPPORTED", evidence: [{ chunk_id: "c1", quote: "rose by 12%" }] },
    { statement: "It will work everywhere.", finding_type: "UNVERIFIED", evidence: [] },
  ],
  limitations: ["Small samples."],
});
const passages = new Map<string, Passage>([["c1", { chunkId: "c1", filename: "a.pdf", pageStart: 4, section: "Results" }]]);

describe("exportMarkdown", () => {
  it("leaves unverified claims out by default and says so", () => {
    const md = exportMarkdown("Review", payload, passages, false);
    expect(md).toContain("**Supported:** Yield rose by 12%.");
    expect(md).toContain("a.pdf, p. 4, Results: “rose by 12%”");
    expect(md).not.toContain("It will work everywhere.");
    expect(md).toContain("1 unverified claim was left out.");
    expect(md).toContain("## Limitations");
  });

  it("includes them, labelled, when asked", () => {
    const md = exportMarkdown("Review", payload, passages, true);
    expect(md).toContain("**Unverified:** It will work everywhere.");
    expect(md).not.toContain("left out");
  });
});

describe("exportMarkdown for design agents", () => {
  it("adds hypotheses with their platform checks", () => {
    const raw = { summary: "s", claims: [], limitations: [], questions: [{ question: "How accurate in the field?" }],
      hypotheses: [{ statement: "Field accuracy is lower.", independent_variables: ["setting"],
                     dependent_variables: ["accuracy", "time"], null_hypothesis: "No difference.",
                     falsification_test: "Refuted if not lower.", flags: ["COMPOUND"] }] };
    const md = exportMarkdown("QH", readPayload(raw), new Map(), false, "question-hypothesis/1");
    expect(md).toContain("## Research questions");
    expect(md).toContain("1. Field accuracy is lower.");
    expect(md).toContain("Platform check: May be compound");
  });

  it("adds the design, alternatives and the ethics flag", () => {
    const raw = { summary: "s", claims: [], limitations: [],
      recommended_design: { approach: "QUANTITATIVE", design: "Controlled comparison", rationale: "Direct." },
      alternatives: [{ approach: "MIXED", design: "Survey", trade_offs: "Slower." }], procedure: ["Collect"],
      validity_threats: [], ethics_review_likely: true, ethics_notes: ["Involves farmers."] };
    const md = exportMarkdown("M", readPayload(raw), new Map(), false, "methodology/1");
    expect(md).toContain("**Controlled comparison** (QUANTITATIVE)");
    expect(md).toContain("- **Survey** (MIXED): Slower.");
    expect(md).toContain("**Ethics approval is likely to be needed.**");
  });
});
