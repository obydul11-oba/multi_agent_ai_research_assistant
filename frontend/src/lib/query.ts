import { QueryClient } from "@tanstack/react-query";
import { ApiError } from "./api-client/client";

/** Query keys (Ch.21.6): everything project-scoped starts with the project id, so a project can be dropped at once. */
export const keys = {
  me: ["me"] as const,
  agents: ["agents"] as const,
  projects: (status?: string) => ["projects", { status: status ?? "ALL" }] as const,
  project: (projectId: string) => ["project", projectId] as const,
  execution: (executionId: string) => ["execution", executionId] as const,
  stage: (executionId: string) => ["stage", executionId] as const,
};

export function makeQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 30_000,
        // Client errors will not change on retry; network and 5xx errors may.
        retry: (count, error) =>
          count < 2 && !(error instanceof ApiError && error.status >= 400 && error.status < 500),
        refetchOnWindowFocus: false,
      },
      mutations: { retry: false },
    },
  });
}
