import { execFileSync } from "node:child_process";

/**
 * Clears the per-IP register and sign-in counters on the local Compose stack (every journey reaches the API from the
 * dev server's address, and the suite registers more than 10 users an hour). Elsewhere this does nothing.
 */
export function clearAuthLimits(): void {
  try {
    execFileSync("docker", ["exec", "rw-redis-1", "redis-cli", "DEL", "rw:rl:auth:register:ip:127.0.0.1",
                            "rw:rl:auth:login:ip:127.0.0.1"], { stdio: "ignore" });
  } catch {
    // not the local stack
  }
}
