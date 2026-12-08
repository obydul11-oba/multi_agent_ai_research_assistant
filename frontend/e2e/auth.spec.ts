import { expect, test } from "@playwright/test";
import { expectAccessible, newUser, PASSWORD, registerThroughUi } from "./helpers";

test("a signed-out visitor is sent to sign in and comes back afterwards", async ({ page }) => {
  await page.goto("/projects?status=ARCHIVED");
  await expect(page).toHaveURL(/\/login\?next=%2Fprojects%3Fstatus%3DARCHIVED$/);
  await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible();
  await expectAccessible(page);

  const user = newUser("redirect");
  await page.request.post("/api/v1/auth/register",
    { data: { email: user.email, password: PASSWORD, displayName: user.name } });
  await page.getByLabel("Email").fill(user.email);
  await page.getByLabel("Password").fill(PASSWORD);
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page).toHaveURL(/\/projects\?status=ARCHIVED$/);
  await expect(page.getByRole("link", { name: "Archived", exact: true })).toHaveAttribute("aria-current", "page");
});

test("register, see the first-use dashboard, sign out, and sign in again", async ({ page }) => {
  await page.goto("/register");
  await expectAccessible(page);
  await page.getByRole("button", { name: "Create account" }).click();
  await expect(page.getByText("Use at least 12 characters")).toBeVisible();

  const user = newUser("journey");
  await registerThroughUi(page, user);
  await expect(page.getByRole("heading", { name: `Welcome, ${user.name}` })).toBeVisible();
  await expect(page.getByText("Start your first project")).toBeVisible();
  await expect(page.getByRole("heading", { name: "Available agents" })).toBeVisible();
  await expect(page.getByRole("heading", { name: "Literature Review Agent" })).toBeVisible();
  await expectAccessible(page);

  await page.getByRole("button", { name: /^Account:/ }).click();
  await page.getByRole("menuitem", { name: "Sign out" }).click();
  await expect(page).toHaveURL(/\/login/);
  await page.goto("/dashboard");
  await expect(page).toHaveURL(/\/login\?next=%2Fdashboard$/);

  await page.getByLabel("Email").fill(user.email);
  await page.getByLabel("Password").fill("not the password at all");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("alert").filter({ hasText: "Could not sign in" }))
    .toContainText("The email or password is incorrect.");
  await page.getByLabel("Password").fill(PASSWORD);
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page).toHaveURL(/\/dashboard$/);

  // The same email cannot register twice.
  await page.request.post("/api/v1/auth/logout", {
    headers: { "X-CSRF-Token": (await (await page.request.get("/api/v1/auth/me")).json()).csrfToken },
  });
  await page.goto("/register");
  await page.getByLabel("Name").fill(user.name);
  await page.getByLabel("Email").fill(user.email);
  await page.getByLabel("Password").fill(PASSWORD);
  await page.getByRole("button", { name: "Create account" }).click();
  await expect(page.getByText("An account with this email already exists.")).toBeVisible();
});
