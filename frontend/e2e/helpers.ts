import AxeBuilder from "@axe-core/playwright";
import { expect, type Page } from "@playwright/test";

export const PASSWORD = "correct horse battery staple";

export interface User {
  email: string;
  name: string;
}

export function newUser(label: string): User {
  const id = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 7)}`;
  return { email: `e2e-${label}-${id}@example.org`, name: `E2E ${label}` };
}

export async function registerThroughUi(page: Page, user: User): Promise<void> {
  await page.goto("/register");
  await page.getByLabel("Name").fill(user.name);
  await page.getByLabel("Email").fill(user.email);
  await page.getByLabel("Password").fill(PASSWORD);
  await page.getByRole("button", { name: "Create account" }).click();
  await expect(page).toHaveURL(/\/dashboard$/);
}

/** No serious or critical WCAG 2.x A/AA violations (NFR-12: WCAG 2.2 AA for core flows). */
export async function expectAccessible(page: Page): Promise<void> {
  const result = await new AxeBuilder({ page })
    .withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"])
    .analyze();
  const serious = result.violations.filter((v) => v.impact === "serious" || v.impact === "critical");
  expect(serious.map((v) => `${v.id}: ${v.nodes.map((n) => n.target.join(" ")).join(", ")}`)).toEqual([]);
}

/** Calls the API from the page, through the web app's proxy, with the session cookie and CSRF token. */
export async function apiPost<T = Record<string, unknown>>(page: Page, url: string, body: unknown,
                                                           headers: Record<string, string> = {}): Promise<T> {
  return page.evaluate(async ({ url, body, headers }) => {
    const csrf = (await (await fetch("/api/v1/auth/me")).json()).csrfToken as string;
    const r = await fetch(url, {
      method: "POST", body: JSON.stringify(body),
      headers: { "Content-Type": "application/json", "X-CSRF-Token": csrf, ...headers },
    });
    return r.json();
  }, { url, body, headers }) as Promise<T>;
}

export async function newProject(page: Page, name: string): Promise<string> {
  const p = await apiPost<{ id: string }>(page, "/api/v1/projects", { name, researchTopic: "rice blast detection" });
  return p.id;
}
