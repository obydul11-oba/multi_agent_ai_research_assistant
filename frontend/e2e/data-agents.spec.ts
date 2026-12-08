import { expect, test } from "@playwright/test";
import { apiPost, expectAccessible, newProject, newUser, registerThroughUi, runAgent } from "./helpers";

/**
 * U19 journey (Ch.12.8-12.9, FR-18): a CSV uploaded on the Documents page and profiled; the Statistical Analysis
 * agent offers it in its form and computes on it, the result shows the tool's numbers, assumption checks and the
 * chart; the Dataset Discovery agent lists repository records with unknown licences marked.
 */
test.describe.configure({ timeout: 240_000 });

const TRIAL = ["plot,variety,yield,irrigated",
  ...[4.1, 4.4, 3.9, 4.6, 4.2, 4.0, 4.5, 4.3].map((y, i) => `${i + 1},A,${y},${i % 2 ? "yes" : "no"}`),
  ...[5.0, 5.4, 4.8, 5.6, 5.1, 4.9, 5.3, 5.2].map((y, i) => `${i + 9},B,${y},${i % 2 ? "yes" : "no"}`)].join("\n") + "\n";

test("a CSV is profiled, analysed with tool-computed numbers and charted; datasets are found", async ({ page }) => {
  await registerThroughUi(page, newUser("data"));
  const projectId = await newProject(page, "Data");

  // Upload and profile.
  await page.goto(`/projects/${projectId}/documents`);
  await page.getByLabel("CSV file to upload").setInputFiles({ name: "trial.csv", mimeType: "text/csv", buffer: Buffer.from(TRIAL) });
  await expect(page.getByText("trial.csv: Ready")).toBeVisible({ timeout: 30_000 });
  const item = page.getByRole("list", { name: "Data files" }).getByRole("listitem").filter({ hasText: "trial.csv" });
  await expect(item).toContainText("16 rows · 4 columns");
  await item.getByRole("button", { name: /Columns/ }).click();
  await expect(item.getByRole("row", { name: /yield number 0 16/ })).toBeVisible();
  // A file that is not a usable table is rejected with the reason.
  await page.getByLabel("CSV file to upload").setInputFiles({ name: "ragged.csv", mimeType: "text/csv", buffer: Buffer.from("a,b\n1,2,3\n") });
  await expect(page.getByText(/ragged\.csv: Failed: Row 2 has 3 values/)).toBeVisible({ timeout: 30_000 });
  await expectAccessible(page);

  // The statistics form offers the ready file.
  const files = await page.evaluate(async (p) => (await (await fetch(`/api/v1/projects/${p}/data-files`)).json()).items,
                                    projectId) as { dataFileId: string; filename: string; status: string }[];
  const trial = files.find((f) => f.filename === "trial.csv")!;
  const conv = await apiPost<{ id: string }>(page, `/api/v1/projects/${projectId}/conversations`,
    { agentId: "statistical-analysis", title: "Yield" });
  await page.goto(`/projects/${projectId}/agents/statistical-analysis/c/${conv.id}`);
  await page.getByText("More options").click();
  await expect(page.getByLabel(/Data File Id/i).locator("option", { hasText: "trial.csv (16 rows)" })).toHaveCount(1);

  // Run it and read the result.
  const run = await runAgent(page, projectId, "statistical-analysis", {
    question: "Does variety B yield more than variety A?", design: "Randomised field trial, 16 plots",
    data_file_id: trial.dataFileId,
    variables: [{ name: "yield", type: "CONTINUOUS", role: "OUTCOME" }, { name: "variety", type: "NOMINAL", role: "GROUPING" }],
  });
  expect(run.status).toBe("COMPLETED");
  await page.goto(`/projects/${projectId}/executions/${run.executionId}`);
  await expect(page.getByRole("region", { name: "Recommended test" })).toContainText("Welch");
  const computed = page.getByRole("region", { name: "Computed results" });
  await expect(computed).toContainText("Welch's t-test");
  await expect(computed).toContainText("not written by the model");
  const chart = page.getByRole("img", { name: /mean of yield by variety/ });
  await expect(chart).toBeVisible();
  await page.getByText("Show the values as a table").click();
  await expect(page.getByRole("cell", { name: "5.1625" }).first()).toBeVisible();
  await expect(page.getByText(/Multiple comparisons/).first()).toBeVisible();
  await expectAccessible(page);

  // Datasets: repository records, unknown fields marked, never inferred.
  const ds = await runAgent(page, projectId, "dataset-discovery", {
    task_description: "Rice leaf disease images for classification", licence_constraints: ["cc-by-4.0"] });
  expect(ds.status).toBe("COMPLETED");
  await page.goto(`/projects/${projectId}/executions/${ds.executionId}`);
  const list = page.getByRole("region", { name: "Datasets" });
  await expect(list).toContainText("not legal advice");
  await expect(list.getByRole("listitem").first()).toBeVisible();
  await expect(list).toContainText("Check against your constraints");
  await expectAccessible(page);
});
