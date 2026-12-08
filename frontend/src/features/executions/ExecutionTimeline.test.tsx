import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { describeEvent, ExecutionTimeline } from "./ExecutionTimeline";
import { formatCost } from "./status";

describe("execution timeline", () => {
  it("puts every event type into words, labelling agent-written text", () => {
    expect(describeEvent({ seq: 1, type: "execution.status", payload: { status: "WAITING_FOR_USER" } }).title)
      .toBe("Needs your answer");
    expect(describeEvent({ seq: 2, type: "execution.stage", payload: { name: "reading_documents", done: 2, total: 5 } }))
      .toEqual({ title: "Reading documents", detail: "2 of 5" });
    expect(describeEvent({ seq: 3, type: "execution.tool", payload: { tool: "knowledge_search", outcome: "OK" } }))
      .toEqual({ title: "Tool: knowledge_search", detail: "Succeeded" });
    expect(describeEvent({ seq: 4, type: "execution.error", payload: { code: "DEADLINE_EXCEEDED", message: "Too slow" } }))
      .toEqual({ title: "Error: DEADLINE_EXCEEDED", detail: "Too slow" });
    expect(describeEvent({ seq: 5, type: "handoff.proposed",
                           payload: { suggestedAgentId: "research-discovery", reason: "Need field studies" } }).detail)
      .toBe("Agent-generated reason: Need field studies");
  });

  it("lists events in order", () => {
    render(<ExecutionTimeline events={[
      { seq: 1, type: "execution.status", payload: { status: "QUEUED" } },
      { seq: 2, type: "execution.status", payload: { status: "RUNNING" } },
    ]} />);
    const items = screen.getAllByRole("listitem");
    expect(items.map((i) => i.textContent)).toEqual([expect.stringMatching(/^Queued/), expect.stringMatching(/^Running/)]);
  });

  it("formats micro-dollars", () => {
    expect(formatCost(0)).toBe("$0.00");
    expect(formatCost(1234)).toBe("$0.0012");
    expect(formatCost(2_500_000)).toBe("$2.50");
  });
});
