import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { json, route, seen } from "../../../test/fetch";
import { nav } from "../../../test/navigation";
import { renderWithClient } from "../../../test/render";
import { FindingsPanel } from "./FindingsPanel";
import { HandoffsPanel } from "./HandoffsPanel";
import { SourcesPanel } from "./SourcesPanel";

vi.mock("next/navigation", async () => (await import("../../../test/navigation")).navigationMock());

const UNVERIFIED = { findingId: "f1", statement: "It works everywhere.", findingType: "UNVERIFIED",
  reviewStatus: "PROPOSED", version: 2, stale: false };

beforeEach(() => {
  nav.push.mockReset();
});

describe("FindingsPanel", () => {
  it("asks for an acknowledgement and a note before approving an unverified finding", async () => {
    route({
      "GET /api/v1/projects/p1/findings": () => json(200, { items: [UNVERIFIED] }),
      "GET /api/v1/projects/p1/findings/f1": () => json(200, { ...UNVERIFIED, evidence: [] }),
      "POST /api/v1/projects/p1/findings/f1/approve": () => json(200, { ...UNVERIFIED, reviewStatus: "APPROVED" }),
    });
    renderWithClient(<FindingsPanel projectId="p1" editable params={new URLSearchParams("finding=f1")}
                                    setParam={() => {}} onOpenEvidence={() => {}} />);
    const approve = await screen.findByRole("button", { name: "Approve" });
    expect(approve).toBeDisabled();
    await userEvent.click(screen.getByLabelText(/not backed by located evidence/));
    expect(approve).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/Note \(required/), "Checked by hand.");
    await userEvent.click(approve);
    await screen.findByText("Approved.");
    expect(seen.find((s) => s.path.endsWith("/approve"))?.body).toEqual({ version: 2, note: "Checked by hand.", acknowledgeUnverified: true });
  });

  it("explains a version conflict in words", async () => {
    const supported = { ...UNVERIFIED, findingType: "SUPPORTED" };
    route({
      "GET /api/v1/projects/p1/findings": () => json(200, { items: [supported] }),
      "GET /api/v1/projects/p1/findings/f1": () => json(200, { ...supported, evidence: [] }),
      "POST /api/v1/projects/p1/findings/f1/reject": () => json(409, { code: "VERSION_CONFLICT", title: "Conflict", status: 409 }),
    });
    renderWithClient(<FindingsPanel projectId="p1" editable params={new URLSearchParams("finding=f1")}
                                    setParam={() => {}} onOpenEvidence={() => {}} />);
    await userEvent.click(await screen.findByRole("button", { name: "Reject" }));
    expect(await screen.findByText(/Someone else reviewed or edited this finding/)).toBeInTheDocument();
  });
});

describe("SourcesPanel", () => {
  it("lets the person confirm or dismiss a proposed duplicate", async () => {
    route({
      "GET /api/v1/projects/p1/sources": () => json(200, { items: [
        { sourceId: "s2", title: "Rice blast, again", inclusion: "CANDIDATE", duplicateOfId: "s1", mergeStatus: "PROPOSED" }] }),
      "GET /api/v1/projects/p1/sources/s1": () => json(200, { sourceId: "s1", title: "Rice blast detection" }),
      "POST /api/v1/projects/p1/sources/s2/merge": () => json(200, {}),
    });
    renderWithClient(<SourcesPanel projectId="p1" editable params={new URLSearchParams()} setParam={() => {}} />);
    expect(await screen.findByText(/Possible duplicate of “Rice blast detection”/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Keep separate" }));
    await vi.waitFor(() => expect(seen.some((s) => s.path.endsWith("/merge"))).toBe(true));
    expect(seen.find((s) => s.path.endsWith("/merge"))?.body).toEqual({ decision: "DISMISS" });
  });
});

describe("HandoffsPanel", () => {
  it("opens a conversation, accepts with the edited input and an idempotency key, then goes to the workspace", async () => {
    route({
      "GET /api/v1/projects/p1/handoffs": () => json(200, { items: [{
        handoffId: "h1", status: "PROPOSED", neededCapability: "paper.search", reason: "Too few trials.",
        reasonIsAgentGenerated: true, sourceAgentId: "research-gap", suggestedAgentId: "research-discovery",
        proposedInput: { topic: "rice blast field trials" } }] }),
      "GET /api/v1/agents": () => json(200, { items: [
        { agentId: "research-discovery", name: "Research Discovery Agent", capabilities: ["paper.search"] },
        { agentId: "research-gap", name: "Research Gap Agent", capabilities: [] }] }),
      "GET /api/v1/agents/research-discovery": () => json(200, { agentId: "research-discovery", name: "Research Discovery Agent",
        inputSchema: { type: "object", required: ["topic"], properties: { topic: { type: "string", minLength: 3, maxLength: 300 } } } }),
      "GET /api/v1/projects/p1/documents": () => json(200, { items: [] }),
      "POST /api/v1/projects/p1/conversations": () => json(201, { id: "c9", agentId: "research-discovery" }),
      "POST /api/v1/projects/p1/handoffs/h1/accept": () => json(202, { executionId: "e9", status: "CREATED" }),
    });
    renderWithClient(<HandoffsPanel projectId="p1" editable params={new URLSearchParams()} setParam={() => {}} />);
    expect(await screen.findByText("Agent-generated reason:")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Review and start" }));
    const topic = await screen.findByLabelText(/Topic/);
    expect(topic).toHaveValue("rice blast field trials");
    await userEvent.type(topic, " in Asia");
    await userEvent.click(screen.getByRole("button", { name: "Start Research Discovery Agent" }));
    await vi.waitFor(() => expect(nav.push).toHaveBeenCalled());
    const accept = seen.find((s) => s.path.endsWith("/accept"))!;
    expect(accept.body).toEqual({ conversationId: "c9", input: { topic: "rice blast field trials in Asia" } });
    expect(accept.headers.get("Idempotency-Key")).toMatch(/^[0-9a-f-]{36}$/);
    expect(seen.find((s) => s.path.endsWith("/conversations"))?.body).toEqual(
      { agentId: "research-discovery", title: "Follow-up: Paper search" });
  });
});
