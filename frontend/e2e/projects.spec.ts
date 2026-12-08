import { expect, test } from "@playwright/test";
import { expectAccessible, newUser, registerThroughUi } from "./helpers";

test("create, edit, archive, restore and delete a project", async ({ page }) => {
  await registerThroughUi(page, newUser("projects"));

  await page.getByRole("button", { name: "New project" }).click();
  const dialog = page.getByRole("dialog", { name: "New project" });
  await expect(dialog).toBeVisible();
  await expectAccessible(page);
  await dialog.getByRole("button", { name: "Create project" }).click();
  await expect(dialog.getByText("Enter a name")).toBeVisible();
  await dialog.getByLabel("Name").fill("Rice blast detection");
  await dialog.getByLabel("Research topic").fill("Deep learning for rice leaf disease detection");
  await dialog.getByLabel("Research domain").fill("Computer vision");
  await dialog.getByRole("button", { name: "Create project" }).click();

  await expect(page).toHaveURL(/\/projects\/[0-9a-f-]{36}$/);
  await expect(page.getByRole("heading", { name: "Rice blast detection", level: 1 })).toBeVisible();
  const projectNav = page.getByRole("navigation", { name: "Project" });
  await expect(projectNav.getByRole("link", { name: "Overview" })).toHaveAttribute("aria-current", "page");
  await expectAccessible(page);

  // Edit with optimistic concurrency.
  await page.getByLabel("Research topic").fill("Field-condition rice disease detection");
  await page.getByRole("button", { name: "Save changes" }).click();
  await expect(page.getByText("Saved", { exact: true })).toBeVisible();
  await page.reload();
  await expect(page.getByLabel("Research topic")).toHaveValue("Field-condition rice disease detection");

  // The switcher lists it; project sections are reachable.
  await page.getByRole("button", { name: /^Project:/ }).click();
  await expect(page.getByRole("menuitem", { name: "Rice blast detection" })).toBeVisible();
  await page.keyboard.press("Escape");
  await projectNav.getByRole("link", { name: "Documents" }).click();
  await expect(page.getByRole("heading", { name: "Documents" })).toBeVisible();
  await projectNav.getByRole("link", { name: "Overview" }).click();

  // Archive: read-only, listed under Archived.
  await page.getByRole("button", { name: "Archive project" }).click();
  await expect(page.getByText("This project is archived")).toBeVisible();
  await expect(page.getByRole("button", { name: "Save changes" })).toHaveCount(0);
  await page.goto("/projects?status=ARCHIVED");
  await expect(page.getByRole("link", { name: "Rice blast detection" })).toBeVisible();
  await page.getByRole("link", { name: "Rice blast detection" }).click();
  await page.getByRole("button", { name: "Restore project" }).click();
  await expect(page.getByRole("button", { name: "Save changes" })).toBeVisible();

  // Delete: the name must be typed.
  await page.getByRole("button", { name: "Delete project" }).click();
  const del = page.getByRole("dialog", { name: "Delete this project?" });
  await expect(del.getByRole("button", { name: "Delete project" })).toBeDisabled();
  await del.getByRole("textbox").fill("Rice blast detection");
  await del.getByRole("button", { name: "Delete project" }).click();
  await expect(page).toHaveURL(/\/projects\?deleted=/);
  await expect(page.getByText("Project scheduled for deletion")).toBeVisible();
  await expect(page.getByText("No projects yet")).toBeVisible();
  await expectAccessible(page);
});

test("an unknown project is not found", async ({ page }) => {
  await registerThroughUi(page, newUser("missing"));
  await page.goto("/projects/00000000-0000-4000-8000-000000000000");
  await expect(page.getByRole("alert").filter({ hasText: "Project not found" }))
    .toContainText("you do not have access");
});

test("settings: profile and preferences are saved", async ({ page }) => {
  await registerThroughUi(page, newUser("settings"));
  await page.goto("/settings");
  await expectAccessible(page);
  await page.getByLabel("Name").fill("Renamed Researcher");
  await page.getByLabel("Citation style").selectOption("ieee");
  await page.getByLabel("Answer length").selectOption("short");
  await page.getByRole("button", { name: "Save settings" }).click();
  await expect(page.getByText("Your settings were saved.")).toBeVisible();
  await page.reload();
  await expect(page.getByLabel("Citation style")).toHaveValue("ieee");
  await expect(page.getByLabel("Answer length")).toHaveValue("short");
  await expect(page.getByRole("button", { name: "Account: Renamed Researcher" })).toBeVisible();
});
