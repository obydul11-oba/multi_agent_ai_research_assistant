import { defineConfig, devices } from "@playwright/test";

/**
 * Core journeys in a real browser against the real stack (blueprint Ch.28 "End to end: Playwright"). Needs
 * scripts/dev-up.sh and scripts/run-api.sh (plus run-worker.sh for the live-events journey); the web app is started
 * here unless one already runs on WEB_URL.
 */
const WEB_URL = process.env.WEB_URL ?? "http://localhost:3000";

export default defineConfig({
  testDir: "./e2e",
  globalSetup: "./e2e/global-setup.ts",
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  reporter: [["list"]],
  use: { baseURL: WEB_URL, trace: "retain-on-failure" },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
  webServer: {
    command: "npm run dev",
    url: `${WEB_URL}/login`,
    reuseExistingServer: true,
    timeout: 120_000,
  },
});
