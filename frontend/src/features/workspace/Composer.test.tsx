import { readFileSync } from "node:fs";
import { join } from "node:path";
import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { json, route, seen } from "../../../test/fetch";
import { renderWithClient } from "../../../test/render";
import { Composer } from "./Composer";

const AGENT = {
  agentId: "literature-review", name: "Literature Review Agent", version: "1.0.0",
  inputSchema: JSON.parse(readFileSync(join(__dirname, "../../../../contracts/agents/literature-review/1/input.schema.json"), "utf8")),
};
const DOCS = [
  { documentId: "d1", filename: "a.pdf", status: "READY" },
  { documentId: "d2", filename: "b.pdf", status: "PARTIAL" },
];

function setup(start: () => Response) {
  route({
    "POST /api/v1/conversations/c1/messages": () => json(201, { id: "m1", seq: 1 }),
    "POST /api/v1/projects/p1/executions": start,
  });
  const onStarted = vi.fn();
  renderWithClient(<Composer projectId="p1" conversationId="c1" agent={AGENT} documents={DOCS} busyRun={false}
                             prefill="How do the methods compare across papers?" recommendationId="r1"
                             onStarted={onStarted} />);
  return onStarted;
}

describe("Composer", () => {
  it("checks the form in the browser before anything is sent", async () => {
    setup(() => json(202, {}));
    await userEvent.clear(screen.getByLabelText("Question"));
    await userEvent.click(screen.getByRole("button", { name: "Start run" }));
    expect(screen.getByText("Required.")).toBeInTheDocument();
    expect(screen.getByText("Choose at least 1 document.")).toBeInTheDocument();
    expect(seen).toHaveLength(0);
  });

  it("posts the request to the conversation, then starts the run with an idempotency key", async () => {
    const onStarted = setup(() => json(202, { executionId: "e1", status: "CREATED" }));
    expect(screen.getByLabelText("Question")).toHaveValue("How do the methods compare across papers?");
    await userEvent.click(screen.getByLabelText("a.pdf"));
    await userEvent.click(screen.getByLabelText("b.pdf"));
    await userEvent.click(screen.getByRole("button", { name: "Start run" }));
    await vi.waitFor(() => expect(onStarted).toHaveBeenCalledWith("e1"));
    expect(seen.map((s) => `${s.method} ${s.path}`)).toEqual([
      "POST /api/v1/conversations/c1/messages", "POST /api/v1/projects/p1/executions"]);
    expect(seen[0].body).toEqual({ content: "How do the methods compare across papers?",
                                   attachments: [{ documentId: "d1" }, { documentId: "d2" }] });
    expect(seen[1].headers.get("Idempotency-Key")).toMatch(/^[0-9a-f-]{36}$/);
    expect(seen[1].body).toMatchObject({ agentId: "literature-review", conversationId: "c1", recommendationId: "r1",
      input: { question: "How do the methods compare across papers?", document_ids: ["d1", "d2"],
               dimensions: ["methodology", "dataset", "results", "limitations"] } });
  });

  it("explains a refusal and does not post the message twice when the person tries again", async () => {
    let calls = 0;
    setup(() => (++calls === 1
      ? json(409, { code: "PREREQUISITE_MISSING", detail: "Needs 2 ready documents." })
      : json(202, { executionId: "e2", status: "CREATED" })));
    await userEvent.click(screen.getByLabelText("a.pdf"));
    await userEvent.click(screen.getByRole("button", { name: "Start run" }));
    expect(await screen.findByText(/The project is missing something this agent needs. Needs 2 ready documents./))
      .toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Start run" }));
    await vi.waitFor(() => expect(calls).toBe(2));
    expect(seen.filter((s) => s.path.endsWith("/messages"))).toHaveLength(1);
    const keys = seen.filter((s) => s.path.endsWith("/executions")).map((s) => s.headers.get("Idempotency-Key"));
    expect(keys[0]).not.toBe(keys[1]);
  });
});
