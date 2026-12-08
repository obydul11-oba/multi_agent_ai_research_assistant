import { QueryClient } from "@tanstack/react-query";
import { ApiError } from "./api-client/client";

/** Query keys (Ch.21.6): everything project-scoped starts with the project id, so a project can be dropped at once. */
export const keys = {
  me: ["me"] as const,
  agents: ["agents"] as const,
  projects: (status?: string) => ["projects", { status: status ?? "ALL" }] as const,
  project: (projectId: string) => ["project", projectId] as const,
  agent: (agentId: string) => ["agent", agentId] as const,
  execution: (executionId: string) => ["execution", executionId] as const,
  stage: (executionId: string) => ["stage", executionId] as const,
  timeline: (executionId: string) => ["timeline", executionId] as const,
  executions: (projectId: string, filters: Record<string, string | undefined> = {}) =>
    ["project", projectId, "executions", filters] as const,
  conversations: (projectId: string) => ["project", projectId, "conversations"] as const,
  conversation: (conversationId: string) => ["conversation", conversationId] as const,
  messages: (conversationId: string) => ["conversation", conversationId, "messages"] as const,
  documents: (projectId: string) => ["project", projectId, "documents"] as const,
  dataFiles: (projectId: string) => ["project", projectId, "data-files"] as const,
  documentStatus: (projectId: string, documentId: string) =>
    ["project", projectId, "documents", documentId, "status"] as const,
  recommendation: (projectId: string, requestId: string) =>
    ["project", projectId, "recommendations", requestId] as const,
  findings: (projectId: string, filters: Record<string, string | undefined> = {}) =>
    ["project", projectId, "findings", filters] as const,
  finding: (projectId: string, findingId: string) => ["project", projectId, "finding", findingId] as const,
  sources: (projectId: string, filters: Record<string, string | undefined> = {}) =>
    ["project", projectId, "sources", filters] as const,
  notes: (projectId: string) => ["project", projectId, "notes"] as const,
  handoffs: (projectId: string, status?: string) => ["project", projectId, "handoffs", status ?? "ALL"] as const,
  passage: (projectId: string, chunkId: string) => ["project", projectId, "passage", chunkId] as const,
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
