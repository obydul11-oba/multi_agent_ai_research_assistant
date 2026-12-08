import { expect, test } from "@playwright/test";
import { expectAccessible, newProject, newUser, registerThroughUi } from "./helpers";
import { buildPdf, PAPER } from "./pdf";

/**
 * U16 journeys (Ch.21.1, Ch.21.2 screens 4-8 and 10): upload a paper straight to storage, ask for an agent, select it,
 * start a run from its schema form, follow it live, and find it again in Runs and Conversations.
 */
test.describe.configure({ timeout: 180_000 });

test("upload a PDF straight to storage and watch it become ready", async ({ page }) => {
  await registerThroughUi(page, newUser("docs"));
  const projectId = await newProject(page, "Library");
  await page.goto(`/projects/${projectId}/documents`);
  await expect(page.getByRole("heading", { name: "Documents" })).toBeVisible();
  await expect(page.getByText("No documents yet")).toBeVisible();
  await expectAccessible(page);

  await page.getByLabel("PDF files to upload").setInputFiles({
    name: "blast-field-trial.pdf", mimeType: "application/pdf", buffer: buildPdf([PAPER, PAPER], "Blast field trial"),
  });
  await expect(page.getByRole("list", { name: "Uploads" })).toContainText("Uploaded");
  const row = page.getByRole("row", { name: /blast-field-trial\.pdf/ });
  await expect(row).toBeVisible();
  // The ingestion worker parses, chunks and embeds it; the table polls until it settles.
  await expect(row.getByRole("cell").nth(1)).toHaveText(/Ready|Partly extracted/, { timeout: 120_000 });
  await expect(row.getByRole("cell").nth(2)).toHaveText("2");

  // The same file again is refused as a duplicate, before any bytes are stored.
  await page.getByLabel("PDF files to upload").setInputFiles({
    name: "copy.pdf", mimeType: "application/pdf", buffer: buildPdf([PAPER, PAPER], "Blast field trial"),
  });
  await expect(page.getByRole("list", { name: "Uploads" })).toContainText("This file is already in the project.");
  await expectAccessible(page);
});

test("ask, select an agent, start it from its form and follow the run", async ({ page }) => {
  await registerThroughUi(page, newUser("ask"));
  const projectId = await newProject(page, "Discovery");

  // Dashboard request box -> Ask, with the text carried over; nothing is analysed until "Find agents".
  await page.goto("/dashboard");
  await page.getByLabel("Request").fill("Find recent papers about rice blast detection in field images");
  await page.getByRole("button", { name: "Find agents" }).click();
  await expect(page).toHaveURL(new RegExp(`/projects/${projectId}/ask\\?q=`));
  await expect(page.getByLabel("Your research request")).toHaveValue(/rice blast detection in field images/);
  await page.getByRole("button", { name: "Find agents" }).click();
  const list = page.getByRole("region", { name: "Suggested agents" });
  const card = list.getByRole("listitem").filter({ hasText: "Research Discovery Agent" });
  await expect(card).toBeVisible();
  await expect(card).toContainText(/match/);
  await expectAccessible(page);

  // Select opens a conversation; the composer is generated from the agent's input schema and prefilled.
  await card.getByRole("button", { name: /Select/ }).click();
  await expect(page).toHaveURL(new RegExp(`/projects/${projectId}/agents/research-discovery/c/[0-9a-f-]+\\?request=`));
  await expect(page.getByLabel("Topic (optional)")).toHaveValue(/rice blast detection in field images/);
  await page.getByText("More options").click();
  await expect(page.getByLabel("Max results (optional)")).toHaveValue("25");
  await expectAccessible(page);

  await page.getByRole("button", { name: "Start run" }).click();
  const thread = page.getByRole("list", { name: "Messages" });
  await expect(thread).toContainText("rice blast detection in field images");
  const panel = page.getByRole("complementary", { name: "Context" });
  await expect(panel.getByRole("region", { name: "Run details" })).toContainText("Completed", { timeout: 90_000 });
  await expect(panel.getByRole("list", { name: "Run timeline" })).toContainText("Queued");
  await expect(panel).toContainText(/model calls?/);
  await expect(panel.getByRole("list", { name: "Run timeline" })).toContainText("Tool: academic_search");
  // The agent's reply lands in the conversation when the run ends.
  await expect(thread).toContainText("Agent (generated)", { timeout: 15_000 });
  await expectAccessible(page);

  // Runs: the history lists it; selecting shows the same run.
  await page.getByRole("navigation", { name: "Project" }).getByRole("link", { name: "Runs" }).click();
  const runs = page.getByRole("list", { name: "Runs" });
  await expect(runs).toContainText("Research Discovery Agent");
  await runs.getByRole("button").first().click();
  await expect(page).toHaveURL(/\?run=/);
  await expect(page.getByRole("region", { name: "Run details" })).toContainText("Completed");
  await page.getByLabel("Status").selectOption("FAILED");
  await expect(page.getByText("No runs match these filters")).toBeVisible();
  await expectAccessible(page);

  // Conversations: grouped by agent, back to the workspace.
  await page.getByRole("navigation", { name: "Project" }).getByRole("link", { name: "Conversations" }).click();
  await expect(page.getByRole("heading", { name: "Research Discovery Agent" })).toBeVisible();
  await page.getByRole("link", { name: /rice blast detection/ }).click();
  await expect(page).toHaveURL(/\/agents\/research-discovery\/c\//);
  await expectAccessible(page);
});

test("the agent directory lists agents with what they need and opens a workspace", async ({ page }) => {
  await registerThroughUi(page, newUser("agents"));
  const projectId = await newProject(page, "Directory");
  await page.goto(`/projects/${projectId}/agents`);
  const card = page.getByRole("list", { name: "Agents" }).getByRole("listitem")
    .filter({ hasText: "Literature Review Agent" });
  await expect(card).toContainText(/ready documents/);
  await expectAccessible(page);
  await card.getByRole("button", { name: /Start a conversation/ }).click();
  await expect(page).toHaveURL(/\/agents\/literature-review\/c\//);
  // No documents yet: the picker says so, and the form refuses to start without one.
  await expect(page.getByText("No documents are ready yet.")).toBeVisible();
  await page.getByLabel("Question").fill("How do the detection methods compare?");
  await page.getByRole("button", { name: "Start run" }).click();
  await expect(page.getByText("Choose at least 1 document.")).toBeVisible();
  await expectAccessible(page);
});
