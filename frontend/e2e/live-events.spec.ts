import { expect, test } from "@playwright/test";
import { newUser, registerThroughUi } from "./helpers";

/**
 * The execution event stream reaches the browser through the web app's /api proxy (Ch.20.7, Ch.21.7), with the
 * session cookie, as the SSE hook will use it.
 */
test("execution events stream through the proxy", async ({ page }) => {
  await registerThroughUi(page, newUser("sse"));
  const statuses = await page.evaluate(async () => {
    const csrf = (await (await fetch("/api/v1/auth/me")).json()).csrfToken as string;
    const post = (url: string, body: unknown, extra: Record<string, string> = {}) => fetch(url, {
      method: "POST", body: JSON.stringify(body),
      headers: { "Content-Type": "application/json", "X-CSRF-Token": csrf, ...extra },
    }).then((r) => r.json());
    const project = await post("/api/v1/projects", { name: "Live", researchTopic: "rice blast detection" });
    const conv = await post(`/api/v1/projects/${project.id}/conversations`,
      { agentId: "research-discovery", title: "Find papers" });
    const run = await post(`/api/v1/projects/${project.id}/executions`,
      { agentId: "research-discovery", conversationId: conv.id, input: { topic: "rice blast detection" } },
      { "Idempotency-Key": crypto.randomUUID() });
    return new Promise<string[]>((resolve) => {
      const seen: string[] = [];
      const es = new EventSource(`/api/v1/executions/${run.executionId}/events`);
      es.addEventListener("execution.status", (e) => {
        const { status } = JSON.parse((e as MessageEvent).data);
        seen.push(status);
        if (["COMPLETED", "FAILED", "CANCELLED"].includes(status)) {
          es.close();
          resolve(seen);
        }
      });
      setTimeout(() => { es.close(); resolve(seen); }, 45_000);
    });
  });
  expect(statuses.length).toBeGreaterThan(0);
  expect(statuses.at(-1)).toBe("COMPLETED");
});
