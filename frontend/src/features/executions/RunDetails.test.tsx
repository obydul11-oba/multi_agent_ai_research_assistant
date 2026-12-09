import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeAll, describe, expect, it, vi } from "vitest";
import { json, route, seen } from "../../../test/fetch";
import { renderWithClient } from "../../../test/render";
import { RunDetails } from "./RunDetails";

vi.mock("next/navigation", async () => (await import("../../../test/navigation")).navigationMock());

class SilentSource {
  addEventListener() {}
  close() {}
  onopen = null;
}

beforeAll(() => {
  vi.stubGlobal("EventSource", SilentSource);
});

const RUN = { executionId: "e1", projectId: "p1", conversationId: "c1", agentId: "research-gap", attemptCount: 1,
  cancelRequested: false, createdAt: "2026-12-08T10:00:00Z" };
const TIMELINE = { events: [], truncated: false,
  usage: { llmCalls: 1, inputTokens: 10, outputTokens: 5, toolCalls: 0, costMicroUsd: 0 } };

function setup(run: Record<string, unknown>, extra: Record<string, () => Response> = {}) {
  route({
    "GET /api/v1/executions/e1": () => json(200, { ...RUN, ...run }),
    "GET /api/v1/executions/e1/timeline": () => json(200, TIMELINE),
    "GET /api/v1/agents": () => json(200, { items: [{ agentId: "research-gap", name: "Research Gap Analysis Agent" }] }),
    ...extra,
  });
}

describe("RunDetails", () => {
  it("shows the agent's question, labelled as generated, and sends the answer", async () => {
    setup({ status: "WAITING_FOR_USER", pendingQuestion: { question: "Rice only, or wheat too?" } },
          { "POST /api/v1/executions/e1/answer": () => json(202, { status: "QUEUED" }) });
    renderWithClient(<RunDetails executionId="e1" editable />);
    expect(await screen.findByText("Rice only, or wheat too?")).toBeInTheDocument();
    expect(screen.getByText("Agent-generated question:")).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText("Your answer"), "Rice only.");
    await userEvent.click(screen.getByRole("button", { name: "Send answer" }));
    await vi.waitFor(() => expect(seen.find((s) => s.method === "POST")?.body).toEqual({ answer: "Rice only." }));
    expect(screen.getByRole("button", { name: "Cancel run" })).toBeInTheDocument();
  });

  it("explains a failure and resumes it as a new run", async () => {
    const onResumed = vi.fn();
    setup({ status: "FAILED", error: { code: "DEADLINE_EXCEEDED", message: "The run took too long." } },
          { "POST /api/v1/executions/e1/resume": () => json(202, { executionId: "e2", resumedFromId: "e1", status: "CREATED" }) });
    renderWithClient(<RunDetails executionId="e1" editable onResumed={onResumed} />);
    expect(await screen.findByText("The run took too long.")).toBeInTheDocument();
    expect(screen.getByText("$0.00 (1 model call, 0 tool calls)")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Resume as a new run" }));
    await vi.waitFor(() => expect(onResumed).toHaveBeenCalledWith("e2"));
    expect(seen.find((s) => s.path.endsWith("/resume"))?.headers.get("Idempotency-Key")).toMatch(/^[0-9a-f-]{36}$/);
  });

  it("notices a finished run by re-reading it when no live event arrives", async () => {
    let reads = 0;
    setup({}, { "GET /api/v1/executions/e1": () => json(200, { ...RUN, status: ++reads < 2 ? "RUNNING" : "COMPLETED" }) });
    renderWithClient(<RunDetails executionId="e1" editable />);
    expect(await screen.findByText("Running")).toBeInTheDocument();
    expect(await screen.findByText("Completed", {}, { timeout: 6000 })).toBeInTheDocument();
  }, 10000);

  it("offers no controls to a viewer", async () => {
    setup({ status: "WAITING_FOR_USER", pendingQuestion: { question: "Which crop?" } });
    renderWithClient(<RunDetails executionId="e1" editable={false} />);
    expect(await screen.findByText("An editor of this project can answer it.")).toBeInTheDocument();
    expect(screen.queryByRole("button")).toBeNull();
  });
});
