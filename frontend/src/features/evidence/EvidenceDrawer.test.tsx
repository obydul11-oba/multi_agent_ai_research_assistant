import { screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { json, route } from "../../../test/fetch";
import { renderWithClient } from "../../../test/render";
import { EvidenceDrawer } from "./EvidenceDrawer";

describe("EvidenceDrawer", () => {
  it("shows the passage with the quote highlighted, its page, section, checks and warnings", async () => {
    route({
      "GET /api/v1/projects/p1/chunks/c1": () => json(200, {
        chunkId: "c1", documentId: "d1", filename: "a.pdf", versionNo: 1, pageStart: 4, pageEnd: 4,
        section: "Results", text: "Overall, the yield rose by 12% in treated plots.", current: true }),
      "GET /api/v1/projects/p1/documents/d1/status": () => json(200, { warnings: ["Page 3 had no text layer"] }),
      "GET /api/v1/projects/p1/sources/s1": () => json(200, { sourceId: "s1", title: "A field trial", doi: "10.1/x",
        verificationStatus: "VERIFIED" }),
    });
    renderWithClient(<EvidenceDrawer projectId="p1" onClose={() => {}} target={{
      chunkId: "c1", claim: "Yield rose.",
      evidence: { chunkId: "c1", sourceId: "s1", quote: "yield rose by 12%", supportVerdict: "SUPPORTS",
                  quoteLocated: true, page: 4, section: "Results" } }} />);
    const mark = await screen.findByText("yield rose by 12%", { selector: "mark" });
    expect(mark).toBeInTheDocument();
    expect(screen.getByText(/Page 4 · Results/)).toBeInTheDocument();
    expect(await screen.findByText("Page 3 had no text layer")).toBeInTheDocument();
    expect(await screen.findByText("Verified")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /DOI 10.1\/x/ })).toHaveTextContent("(doi.org)");
    expect(screen.getByRole("button", { name: "Open the PDF at page 4" })).toBeInTheDocument();
  });
});
