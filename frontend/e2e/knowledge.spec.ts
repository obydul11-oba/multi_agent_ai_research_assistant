import { expect, test, type Page } from "@playwright/test";
import { apiGet, expectAccessible, newProject, newUser, registerThroughUi, runAgent, uploadReady } from "./helpers";
import { clearAuthLimits } from "./limits";
import { buildPdf, PAPER } from "./pdf";

/**
 * U17 journeys (Ch.21.2 #8 and #11, Ch.21.8, Ch.24.6): read a result with its claims, open the cited passage with
 * the quote highlighted, export without unverified claims, review findings, keep notes, and act on a follow-up
 * suggestion, all on the fake model provider.
 */
test.describe.configure({ mode: "serial", timeout: 300_000 });

// One signed-in user for both journeys (registration is limited per IP and the whole suite shares the address).
let page: Page;
test.beforeAll(async ({ browser }, info) => {
  clearAuthLimits();
  page = await (await browser.newContext({ baseURL: info.project.use.baseURL })).newPage();
  await registerThroughUi(page, newUser("knowledge"));
});
test.afterAll(async () => page.context().close());

const OTHER = [
  "Leaf blast lesions were detected with a convolutional network on drone images of paddy fields.",
  "The network was trained on 4,000 labelled images from a single season in one district.",
  "Precision was 0.88 and recall 0.83 on field images from a second district.",
  "The authors note that the model has not been validated across seasons.",
];

test("a literature review: evidence, export, findings review and notes", async () => {
  const projectId = await newProject(page, "Review");
  const documentIds = await uploadReady(page, projectId, [
    { name: "field-trial.pdf", buffer: buildPdf([PAPER, PAPER], "Field trial") },
    { name: "drone-images.pdf", buffer: buildPdf([OTHER, OTHER], "Drone images") },
  ]);
  const run = await runAgent(page, projectId, "literature-review",
    { question: "How is rice blast detected in field conditions?", document_ids: documentIds });
  expect(run.status).toBe("COMPLETED");

  // The result: claims grouped by type, each SUPPORTED claim opens its passage in one click (Ch.21.8).
  await page.goto(`/projects/${projectId}/executions/${run.executionId}`);
  const claims = page.getByRole("region", { name: "Claims" });
  await expect(claims).toContainText("Supported");
  await expect(page.getByRole("region", { name: "Summary" })).toContainText("Written by the agent");
  await expectAccessible(page);
  await claims.getByRole("button", { name: /^Passage 1/ }).first().click();
  const drawer = page.getByRole("dialog", { name: "Evidence" });
  await expect(drawer.locator("mark")).toBeVisible();
  await expect(drawer).toContainText(/Page \d/);
  await expect(drawer.getByRole("button", { name: /Open the PDF at page \d/ })).toBeVisible();
  await expectAccessible(page);
  await page.keyboard.press("Escape");
  await expect(drawer).toBeHidden();

  // Export: Markdown with citations; unverified claims stay out unless included.
  const download = page.waitForEvent("download");
  await page.getByRole("button", { name: "Export as Markdown" }).click();
  const file = await download;
  const text = await (await file.createReadStream()).toArray().then((b) => Buffer.concat(b).toString("utf8"));
  expect(text).toContain("## Claims");
  expect(text).toMatch(/\.pdf, p\. \d/);
  expect(text).not.toContain("**Unverified:**");

  // Review: the claim links to its finding in Knowledge; approve it.
  await claims.getByRole("link", { name: "Awaiting review" }).first().click();
  await expect(page).toHaveURL(/\/knowledge\?tab=findings&status=PROPOSED&finding=/);
  const findings = page.getByRole("list", { name: "Findings" });
  await expect(findings.getByRole("list", { name: "Evidence" })).toBeVisible();
  await expectAccessible(page);
  await findings.getByRole("button", { name: "Open passage" }).first().click();
  await expect(page.getByRole("dialog", { name: "Evidence" }).locator("mark")).toBeVisible();
  await page.keyboard.press("Escape");
  await findings.getByLabel("Review note (optional)").fill("Matches the paper.");
  await findings.getByRole("button", { name: "Approve" }).click();
  await expect(page.getByText("Approved.")).toBeVisible();
  await page.getByLabel("Review status").selectOption("APPROVED");
  await expect(page.getByRole("list", { name: "Findings" })).toContainText("Review note: Matches the paper.");

  // Search finds passages and findings.
  await page.getByRole("navigation", { name: "Knowledge sections" }).getByRole("link", { name: "Search" }).click();
  await page.getByLabel("Search this project").fill("greenhouse images");
  await page.getByRole("button", { name: "Search" }).click();
  await expect(page.getByRole("list", { name: "Search results" })).toContainText("Passage");
  await expectAccessible(page);

  // Notes: create, edit, delete.
  await page.getByRole("navigation", { name: "Knowledge sections" }).getByRole("link", { name: "Notes" }).click();
  await page.getByRole("button", { name: "Add a note" }).click();
  await page.getByLabel("Title").fill("Field validation");
  await page.getByRole("textbox", { name: "Note" }).fill("Only **one** study tested in the field.");
  await page.getByRole("button", { name: "Save note" }).click();
  const notes = page.getByRole("list", { name: "Notes" });
  await expect(notes).toContainText("Field validation");
  await expect(notes.locator("strong")).toHaveText("one");
  await expectAccessible(page);
  await notes.getByRole("button", { name: "Edit" }).click();
  await page.getByLabel("Agents may read this note as project context").uncheck();
  await page.getByRole("button", { name: "Save note" }).click();
  await expect(notes).toContainText("Private to people");
  await notes.getByRole("button", { name: "Delete" }).click();
  await notes.getByRole("button", { name: "Delete for good" }).click();
  await expect(page.getByText("No notes yet")).toBeVisible();
});

test("a research gap run suggests a search; accepting it starts discovery, whose sources can be included",
  async () => {
    const projectId = await newProject(page, "Gaps");
    const documentIds = await uploadReady(page, projectId, [
      { name: "field-trial.pdf", buffer: buildPdf([PAPER, PAPER], "Field trial") },
    ]);
    const run = await runAgent(page, projectId, "research-gap",
      { focus_question: "What is missing in rice blast detection research?", document_ids: documentIds });
    expect(run.status).toBe("COMPLETED");

    await page.goto(`/projects/${projectId}/executions/${run.executionId}`);
    await expect(page.getByRole("region", { name: "Research gaps" })).toBeVisible();
    await expectAccessible(page);
    await page.getByRole("link", { name: "Decide in Knowledge → Follow-ups" }).click();
    const inbox = page.getByRole("list", { name: "Follow-up suggestions" });
    const card = inbox.getByRole("listitem").filter({ hasText: "Paper search" });
    await expect(card).toContainText("Agent-generated reason:");
    await expect(card).toContainText("Waiting for you");
    await expectAccessible(page);
    await card.getByRole("button", { name: "Review and start" }).click();
    await expect(card.getByRole("form", { name: "Follow-up input" })).toBeVisible();
    await expectAccessible(page);
    await card.getByRole("button", { name: /^Start / }).click();
    await expect(page).toHaveURL(/\/agents\/research-discovery\/c\/[0-9a-f-]+$/);
    await expect(page.getByRole("complementary", { name: "Context" }).getByRole("region", { name: "Run details" }))
      .toContainText("Completed", { timeout: 120_000 });

    // The discovery run's candidates are sources; include one.
    await page.goto(`/projects/${projectId}/knowledge?tab=sources`);
    const sources = page.getByRole("list", { name: "Sources" });
    await expect(sources.getByRole("listitem").first()).toBeVisible();
    await expectAccessible(page);
    const first = sources.getByRole("listitem")
      .filter({ has: page.getByRole("button", { name: "Include", exact: true }) }).first();
    const title = (await first.getByRole("heading").textContent())!;
    await first.getByRole("button", { name: "Include", exact: true }).click();
    await expect(sources.getByRole("listitem").filter({ hasText: title })).toContainText("Included");
    // Included: the uploaded paper (a source by upload) and the candidate just included.
    await page.getByLabel("Inclusion").selectOption("INCLUDED");
    await expect(sources.getByRole("listitem")).toHaveCount(2);
    await expect(sources).toContainText(title);

    const handoffs = await apiGet<{ items: { status: string }[] }>(page, `/api/v1/projects/${projectId}/handoffs`);
    expect(handoffs.items.map((h) => h.status)).toContain("ACCEPTED");
  });
