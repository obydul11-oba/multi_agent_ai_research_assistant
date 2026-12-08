import { render, screen, within } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { exportMarkdown } from "./exportMarkdown";
import { readPayload } from "./payload";
import { ReviewView, WritingView } from "./WritingViews";

const WRITING = {
  summary: "s", claims: [], limitations: [],
  text: "Blast lowers yields [S1].\nMost rice is grown in Asia [needs source].",
  change_rationale: ["Joined two sentences."],
  citation_map: [{ marker: "[S1]", source_id: "s-1", document_id: null, label: "Silva et al. (2021) Rice blast" },
                 { marker: "[D1]", source_id: null, document_id: "d-1", label: "notes.pdf" }],
  needs_source: ["Most rice is grown in Asia [needs source]."],
  references: ["[S1] Silva, A. (2021). Rice blast."],
  preservation_notes: ["Numbers in your draft that the revision does not contain: 38."],
  disclosure: "AI-assisted text: you are responsible for disclosing AI assistance.",
};

const REVIEW = {
  summary: "s", claims: [], limitations: ["This review is feedback."],
  strengths: ["Clear aims."],
  issues: [
    { severity: "MINOR", category: "CLARITY", location: { quote: "The authors used three sites." },
      explanation: "Why three sites?", suggestion: "Explain the choice of sites.", flags: [] },
    { severity: "MAJOR", category: "EVIDENCE", location: { page: 3, section: "Results", quote: "Yields rose by 40%." },
      explanation: "No data is given.", suggestion: "Add the table.", flags: ["HARSH_WORDING"] },
  ],
  unsupported_claims: [{ quote: "Blast is everywhere.", page: 2, reason: "No source." }],
  citation_checks: [
    { reference: "10.5555/fake.missing", doi: "10.5555/fake.missing", status: "NOT_FOUND", checked_by: "TOOL" },
    { reference: "Smith (2019)", doi: null, status: "UNVERIFIED", checked_by: "NOT_CHECKED", note: "Not checked in this run." },
  ],
};

describe("WritingView", () => {
  it("shows the disclosure, marks what needs a source and lists the citation keys", () => {
    render(<WritingView raw={WRITING} />);
    expect(screen.getByText(/responsible for disclosing AI assistance/)).toBeInTheDocument();
    const text = screen.getByRole("region", { name: /^Text/ });
    expect(within(text).getAllByText("[needs source]").length).toBeGreaterThanOrEqual(1);
    expect(within(text).getByTitle("Silva et al. (2021) Rice blast")).toHaveTextContent("[S1]");
    const table = screen.getByRole("table", { name: /Citation keys/ });
    expect(within(table).getByRole("row", { name: /\[D1\] notes\.pdf Project document/ })).toBeInTheDocument();
    expect(screen.getByText("[S1] Silva, A. (2021). Rice blast.")).toBeInTheDocument();
    expect(screen.getByText(/does not contain: 38/)).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Needs a source (1)" })).toBeInTheDocument();
  });

  it("exports the text with the disclosure and references", () => {
    const md = exportMarkdown("T", readPayload(WRITING), new Map(), false, "academic-writing/1");
    expect(md).toContain("> AI-assisted text");
    expect(md).toContain("## Text\n\nBlast lowers yields [S1].");
    expect(md).toContain("## References\n\n- [S1] Silva, A. (2021). Rice blast.");
  });
});

describe("ReviewView", () => {
  it("says it is not a decision and lists located issues, major first, with the platform's flags", () => {
    render(<ReviewView raw={REVIEW} />);
    expect(screen.getByText(/gives no\s+accept or reject verdict/)).toBeInTheDocument();
    const issues = within(screen.getByRole("region", { name: "Issues (2)" })).getAllByRole("listitem");
    expect(issues[0]).toHaveTextContent("Major");
    expect(issues[0]).toHaveTextContent("page 3 · Results");
    expect(issues[0]).toHaveTextContent("Yields rose by 40%.");
    expect(issues[0]).toHaveTextContent("harsh wording");
    expect(issues[1]).not.toHaveTextContent("harsh wording");
    const checks = screen.getByRole("table", { name: /verification status/ });
    expect(within(checks).getByRole("row", { name: /10\.5555\/fake\.missing .* Not found Agent's tool/ })).toBeInTheDocument();
    expect(within(checks).getByRole("row", { name: /Smith \(2019\) – Not verified Not checked/ })).toBeInTheDocument();
    expect(screen.getByText(/“Blast is everywhere\.” \(page 2\)/)).toBeInTheDocument();
  });

  it("exports issues, unsupported claims and the citation table", () => {
    const md = exportMarkdown("T", readPayload(REVIEW), new Map(), false, "critical-reviewer/1");
    expect(md).toContain("_Feedback, not a peer-review decision._");
    expect(md).toContain("2. **MAJOR** (evidence) at p. 3, Results: No data is given.");
    expect(md).toContain("| Smith (2019) | – | UNVERIFIED | NOT_CHECKED |");
  });
});
