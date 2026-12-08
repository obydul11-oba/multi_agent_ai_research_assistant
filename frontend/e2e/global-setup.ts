import { clearAuthLimits } from "./limits";

/**
 * Every journey registers and signs in a fresh user, and both are limited per IP (Ch.25; all requests reach the API
 * from the dev server's address). On the local Compose stack the two counters are cleared first; elsewhere this does
 * nothing.
 */
export default async function globalSetup() {
  clearAuthLimits();
  const api = process.env.API_ORIGIN ?? "http://localhost:8080";
  const health = await fetch(`${api}/actuator/health`).catch(() => null);
  if (!health?.ok) throw new Error(`The API is not running at ${api}: start scripts/run-api.sh first.`);
}
