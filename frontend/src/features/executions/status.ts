import type { ExecutionStatus } from "@/lib/api-client/types";

/** Ch.11.1 states in words: what the person should expect next, not just the state name. */
export const STATUS_LABEL: Record<ExecutionStatus, string> = {
  CREATED: "Starting",
  QUEUED: "Queued",
  RUNNING: "Running",
  WAITING_FOR_USER: "Needs your answer",
  COMPLETED: "Completed",
  FAILED: "Failed",
  CANCELLED: "Cancelled",
};

export const STATUSES = Object.keys(STATUS_LABEL) as ExecutionStatus[];

export function statusLabel(status: string | undefined): string {
  return STATUS_LABEL[status as ExecutionStatus] ?? status ?? "Unknown";
}

export function isTerminal(status: string | undefined): boolean {
  return status === "COMPLETED" || status === "FAILED" || status === "CANCELLED";
}

export function isActive(status: string | undefined): boolean {
  return !!status && !isTerminal(status);
}

/** Stage names from the runtime (snake_case) in words. */
export function stageLabel(name: string | undefined): string {
  if (!name) return "";
  const t = name.replace(/_/g, " ");
  return t.charAt(0).toUpperCase() + t.slice(1);
}

/** micro-USD to dollars, with enough places for small runs. */
export function formatCost(microUsd: number | undefined): string {
  const usd = (microUsd ?? 0) / 1_000_000;
  return usd === 0 ? "$0.00" : usd < 0.01 ? `$${usd.toFixed(4)}` : `$${usd.toFixed(2)}`;
}
