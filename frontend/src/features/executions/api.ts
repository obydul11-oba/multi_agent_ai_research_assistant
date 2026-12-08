"use client";

import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, call } from "@/lib/api-client/client";
import type { Execution } from "@/lib/api-client/types";
import { keys } from "@/lib/query";
import { isActive } from "./status";

export interface ExecutionFilters {
  agentId?: string;
  status?: string;
  conversationId?: string;
}

/** Execution history of a project, newest first (Ch.20.7); filters are optional. */
export function useExecutions(projectId: string, filters: ExecutionFilters = {}) {
  return useInfiniteQuery({
    queryKey: keys.executions(projectId, { ...filters }),
    queryFn: ({ pageParam }) => call(api.GET("/api/v1/projects/{projectId}/executions", {
      params: { path: { projectId }, query: { ...filters, cursor: pageParam, limit: 25 } },
    })),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
}

export function useExecution(executionId: string | undefined) {
  return useQuery({
    queryKey: keys.execution(executionId ?? ""),
    queryFn: () => call(api.GET("/api/v1/executions/{executionId}", {
      params: { path: { executionId: executionId! } },
    })),
    enabled: !!executionId,
  });
}

/** Stored events and spend of a run; refreshed by the live stream while it runs. */
export function useTimeline(executionId: string | undefined) {
  return useQuery({
    queryKey: keys.timeline(executionId ?? ""),
    queryFn: () => call(api.GET("/api/v1/executions/{executionId}/timeline", {
      params: { path: { executionId: executionId! } },
    })),
    enabled: !!executionId,
  });
}

/** After any change to a run: its project's lists and its conversation's messages may have moved too. */
function useRefreshRun() {
  const qc = useQueryClient();
  return (e: Pick<Execution, "executionId" | "projectId" | "conversationId"> | undefined) => {
    if (e?.executionId) {
      void qc.invalidateQueries({ queryKey: keys.execution(e.executionId) });
      void qc.invalidateQueries({ queryKey: keys.timeline(e.executionId) });
    }
    if (e?.projectId) void qc.invalidateQueries({ queryKey: ["project", e.projectId, "executions"] });
    if (e?.conversationId) void qc.invalidateQueries({ queryKey: keys.messages(e.conversationId) });
  };
}

export interface StartBody {
  agentId: string;
  conversationId: string;
  recommendationId?: string;
  input: Record<string, unknown>;
}

/**
 * Starts a user-approved run (Ch.20.7). The idempotency key is made per click by the caller, so a retried request
 * after a network failure does not start a second run.
 */
export function useStartExecution(projectId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ body, idempotencyKey }: { body: StartBody; idempotencyKey: string }) =>
      call(api.POST("/api/v1/projects/{projectId}/executions", {
        params: { path: { projectId }, header: { "Idempotency-Key": idempotencyKey } },
        body,
      })),
    onSuccess: (_, { body }) => {
      void qc.invalidateQueries({ queryKey: ["project", projectId, "executions"] });
      void qc.invalidateQueries({ queryKey: keys.messages(body.conversationId) });
    },
  });
}

export function useCancelExecution(execution: Execution | undefined) {
  const refresh = useRefreshRun();
  return useMutation({
    mutationFn: () => call(api.POST("/api/v1/executions/{executionId}/cancel", {
      params: { path: { executionId: execution!.executionId! } },
    })),
    onSuccess: () => refresh(execution),
  });
}

export function useAnswerExecution(execution: Execution | undefined) {
  const refresh = useRefreshRun();
  return useMutation({
    mutationFn: (answer: string) => call(api.POST("/api/v1/executions/{executionId}/answer", {
      params: { path: { executionId: execution!.executionId! } }, body: { answer },
    })),
    onSuccess: () => refresh(execution),
  });
}

/** A new run from a FAILED one (Ch.20.7); the new run's id comes back. */
export function useResumeExecution(execution: Execution | undefined) {
  const refresh = useRefreshRun();
  return useMutation({
    mutationFn: (idempotencyKey: string) => call(api.POST("/api/v1/executions/{executionId}/resume", {
      params: { path: { executionId: execution!.executionId! }, header: { "Idempotency-Key": idempotencyKey } },
    })),
    onSuccess: () => refresh(execution),
  });
}

export { isActive };
