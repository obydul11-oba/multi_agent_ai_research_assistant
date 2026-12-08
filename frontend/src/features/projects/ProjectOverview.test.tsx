import { screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { json, route, seen } from "../../../test/fetch";
import { nav } from "../../../test/navigation";
import { renderWithClient } from "../../../test/render";
import { ProjectOverview } from "./ProjectOverview";

vi.mock("next/navigation", async () => (await import("../../../test/navigation")).navigationMock());

const PROJECT = { id: "p1", name: "Rice blast", researchTopic: "Detection", status: "ACTIVE", role: "OWNER",
  version: 3, counts: { documents: 2, sources: 1, approvedFindings: 4, notes: 0 } };

describe("ProjectOverview", () => {
  beforeEach(() => {
    nav.params = { id: "p1" };
  });

  it("saves with If-Match and explains a version conflict", async () => {
    let attempt = 0;
    route({
      "GET /api/v1/projects/p1": () => json(200, PROJECT),
      "PATCH /api/v1/projects/p1": () => (++attempt === 1
        ? json(200, { ...PROJECT, name: "Rice blast v2", version: 4 })
        : json(412, { code: "VERSION_CONFLICT", detail: "stale" })),
    });
    renderWithClient(<ProjectOverview />);
    const name = await screen.findByLabelText("Name");
    expect(screen.getByText("Approved findings").nextSibling).toHaveTextContent("4");
    await userEvent.clear(name);
    await userEvent.type(name, "Rice blast v2");
    await userEvent.click(screen.getByRole("button", { name: "Save changes" }));
    expect(await screen.findByText("Saved")).toBeInTheDocument();
    const patch = seen.find((s) => s.method === "PATCH")!;
    expect(patch.headers.get("If-Match")).toBe('"3"');
    expect(patch.body).toMatchObject({ name: "Rice blast v2" });

    const name2 = await screen.findByLabelText("Name");
    await userEvent.type(name2, "!");
    await userEvent.click(screen.getByRole("button", { name: "Save changes" }));
    expect(await screen.findByRole("status")).toHaveTextContent(/Someone else changed this project/);
    expect(seen.filter((s) => s.method === "PATCH")[1].headers.get("If-Match")).toBe('"4"');
  });

  it("is read-only for a viewer and for an archived project, without owner actions", async () => {
    route({ "GET /api/v1/projects/p1": () => json(200, { ...PROJECT, role: "VIEWER" }) });
    renderWithClient(<ProjectOverview />);
    expect(await screen.findByText("Research topic")).toBeInTheDocument();
    expect(screen.queryByRole("textbox")).toBeNull();
    expect(screen.queryByRole("button", { name: "Delete project" })).toBeNull();
  });

  it("asks an owner to type the name before deleting", async () => {
    route({
      "GET /api/v1/projects/p1": () => json(200, { ...PROJECT, status: "ARCHIVED" }),
      "DELETE /api/v1/projects/p1": () => json(202, { status: "PENDING_DELETION", purgeAfter: "2027-01-07T00:00:00Z" }),
    });
    renderWithClient(<ProjectOverview />);
    expect(await screen.findByText("This project is archived")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Restore project" })).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Delete project" }));
    const dialog = await screen.findByRole("dialog", { name: "Delete this project?" });
    const confirm = within(dialog).getByRole("button", { name: "Delete project" });
    expect(confirm).toBeDisabled();
    await userEvent.type(within(dialog).getByRole("textbox"), "Rice blast");
    await userEvent.click(confirm);
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith("/projects?deleted=Rice%20blast"));
    expect(seen.find((s) => s.method === "DELETE")?.body).toEqual({ confirmName: "Rice blast" });
  });
});
