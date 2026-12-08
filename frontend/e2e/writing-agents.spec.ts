import { expect, test } from "@playwright/test";
import { apiPost, expectAccessible, newProject, newUser, registerThroughUi, runAgent } from "./helpers";

/**
 * U20 journey (Ch.12.10-12.11): Research Discovery fills the project's sources; the Academic Writing form offers them
 * as the allowed sources, its result shows the disclosure, the citation key of the chosen source and what still needs
 * a source; a Critical Reviewer run on a draft shows located issues, no verdict, the citation checks and the
 * proposal to revise the draft.
 */
test.describe.configure({ timeout: 240_000 });

const DRAFT = "Rice blast reduces yields in irrigated systems. Alternate wetting and drying lowered incidence by 38%.";
const REVIEW = "Irrigation strategy strongly affects blast severity in lowland rice. Yields rose by 40% in all treated "
  + "fields, which proves that the regime causes higher yields. See doi:10.5555/fake.missing for the data.";

test("a draft revised with project sources, then a draft reviewed without a verdict", async ({ page }) => {
  await registerThroughUi(page, newUser("writing"));
  const projectId = await newProject(page, "Writing");
  const found = await runAgent(page, projectId, "research-discovery", { query: "rice blast irrigation", max_results: 3 });
  expect(found.status).toBe("COMPLETED");

  // The writing form: the draft first, the project's sources offered as the allowed sources.
  const conv = await apiPost<{ id: string }>(page, `/api/v1/projects/${projectId}/conversations`,
    { agentId: "academic-writing", title: "Results" });
  await page.goto(`/projects/${projectId}/agents/academic-writing/c/${conv.id}`);
  await page.getByLabel(/^Draft text/).fill(DRAFT);
  await page.getByLabel(/^Section type/).selectOption("RESULTS");
  await page.getByText("More options").click();
  const picker = page.getByRole("group", { name: /Allowed source ids/i });
  await expect(picker).toContainText("None selected: every source of the project may be cited.");
  await picker.getByRole("checkbox").first().check();
  await expect(picker).toContainText("1 selected.");
  await expectAccessible(page);
  await page.getByRole("button", { name: "Start run" }).click();
  const panel = page.getByRole("complementary", { name: "Context" });
  await expect(panel.getByRole("region", { name: "Run details" })).toContainText("Completed", { timeout: 120_000 });
  await panel.getByRole("link", { name: "Open the full result" }).click();

  await expect(page.getByText(/responsible for checking it and for disclosing AI assistance/)).toBeVisible();
  const text = page.getByRole("region", { name: /^Text/ });
  await expect(text.locator("abbr", { hasText: "[S1]" })).toHaveCount(1);
  await expect(text.locator("mark", { hasText: "[needs source]" }).first()).toBeVisible();
  await expect(page.getByRole("region", { name: /^Needs a source/ })).toContainText("eaten in Asia");
  const cites = page.getByRole("region", { name: "Citations" });
  await expect(cites.getByRole("row")).toHaveCount(2);                 // header + the one allowed source
  await expect(cites).toContainText("Project source");
  await expect(cites.getByRole("listitem").first()).toContainText("[S1]");
  await expectAccessible(page);

  // The review: located issues, no verdict, the fake DOI not found, and the follow-up to revise the draft.
  const review = await runAgent(page, projectId, "critical-reviewer", { draft_text: REVIEW });
  expect(review.status).toBe("COMPLETED");
  await page.goto(`/projects/${projectId}/executions/${review.executionId}`);
  await expect(page.getByText("Feedback, not a decision")).toBeVisible();
  await expect(page.getByRole("region", { name: "Summary" })).not.toContainText("recommend");
  const issues = page.getByRole("region", { name: "Issues (2)" }).getByRole("listitem");
  await expect(issues.first()).toContainText("Major");
  await expect(issues.nth(1)).toContainText("harsh wording");
  const checks = page.getByRole("table", { name: /verification status/ });
  await expect(checks.getByRole("row", { name: /10\.5555\/fake\.missing .*Not found Agent's tool/ })).toBeVisible();
  await expect(checks.getByRole("row", { name: /Smith et al\. \(2019\) .*Not checked/ })).toBeVisible();
  await expect(page.getByRole("region", { name: "Suggested follow-ups" })).toContainText("writing.revise");
  await expectAccessible(page);
});
