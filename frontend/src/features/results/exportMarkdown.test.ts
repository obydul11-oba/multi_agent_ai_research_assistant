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
