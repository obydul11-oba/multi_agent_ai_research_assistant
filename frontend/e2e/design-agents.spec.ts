import { expect, test } from "@playwright/test";
import { apiPost, expectAccessible, newProject, newUser, registerThroughUi } from "./helpers";

/**
 * U18 journey (Ch.12.6-12.7, Workflow E): a Question and Hypothesis run started from its form with no documents,
 * its hypotheses labelled and flagged on the result screen, then its follow-up suggestion accepted into the
 * Methodology agent after filling in the missing discipline.
 */
test.describe.configure({ timeout: 240_000 });

test("questions and hypotheses, then a methodology from the follow-up", async ({ page }) => {
  await registerThroughUi(page, newUser("design"));
  const projectId = await newProject(page, "Design");
  const conv = await apiPost<{ id: string }>(page, `/api/v1/projects/${projectId}/conversations`,
    { agentId: "question-hypothesis", title: "Questions" });
  await page.goto(`/projects/${projectId}/agents/question-hypothesis/c/${conv.id}`);
  await page.getByLabel("Topic").fill("rice blast detection");
  await page.getByRole("button", { name: "Start run" }).click();
  const panel = page.getByRole("complementary", { name: "Context" });
  await expect(panel.getByRole("region", { name: "Run details" })).toContainText("Completed", { timeout: 120_000 });
  await panel.getByRole("link", { name: "Open the full result" }).click();

  // The result: hypotheses are labelled as hypotheses, the compound one carries the platform's checks.
  const hypotheses = page.getByRole("region", { name: "Hypotheses" });
  await expect(hypotheses).toContainText("never become supported findings");
  await expect(hypotheses.getByRole("listitem").nth(1)).toContainText("May be compound");
  await expect(page.getByRole("region", { name: "Research questions" })).toContainText("field conditions");
  await expect(page.getByRole("region", { name: "Claims" })).toContainText("Hypothesis");
  await expectAccessible(page);

  // The follow-up: the Methodology agent, with the discipline to fill in.
  await page.getByRole("link", { name: "Decide in Knowledge → Follow-ups" }).click();
  const card = page.getByRole("list", { name: "Follow-up suggestions" }).getByRole("listitem")
    .filter({ hasText: "Methodology design" });
  await expect(card).toContainText("Research Methodology Agent");
  await card.getByRole("button", { name: "Review and start" }).click();
  const form = card.getByRole("form", { name: "Follow-up input" });
  await expect(form.getByLabel("Research question")).toHaveValue(/field conditions/);
  await form.getByRole("button", { name: /^Start / }).click();
  await expect(form.getByText("Required.")).toBeVisible();
  await form.getByLabel("Discipline").fill("plant pathology");
  await expectAccessible(page);
  await form.getByRole("button", { name: /^Start / }).click();
  await expect(page).toHaveURL(/\/agents\/methodology\/c\/[0-9a-f-]+$/);
  const mpanel = page.getByRole("complementary", { name: "Context" });
  await expect(mpanel.getByRole("region", { name: "Run details" })).toContainText("Completed", { timeout: 120_000 });
  await mpanel.getByRole("link", { name: "Open the full result" }).click();

  await expect(page.getByRole("region", { name: "Recommended design" })).toContainText("Controlled comparison");
  await expect(page.getByRole("region", { name: "Alternatives" })).toContainText("Trade-offs:");
  await expect(page.getByRole("region", { name: "Threats to validity" })).toContainText("Label noise");
  await expectAccessible(page);
});
