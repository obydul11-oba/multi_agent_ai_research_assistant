"use client";

import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, call } from "@/lib/api-client/client";
import { keys } from "@/lib/query";

const page = { initialPageParam: undefined as string | undefined };

// ---- findings (Ch.20.11, Ch.15.6) ----------------------------------------------------------------------------------

export interface FindingFilters {
  reviewStatus?: string;
  type?: string;
  stale?: string;
  executionId?: string;
}

export function useFindings(projectId: string, filters: FindingFilters) {
  return useInfiniteQuery({
    queryKey: keys.findings(projectId, { ...filters }),
    queryFn: ({ pageParam }) => call(api.GET("/api/v1/projects/{projectId}/findings", {
      params: { path: { projectId }, query: {
        reviewStatus: filters.reviewStatus, type: filters.type, executionId: filters.executionId,
        stale: filters.stale === undefined ? undefined : filters.stale === "true",
        cursor: pageParam, limit: 50,
      } },
    })),
    ...page,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
}

export function useFinding(projectId: string, findingId: string | undefined) {
  return useQuery({
    queryKey: keys.finding(projectId, findingId ?? ""),
    queryFn: () => call(api.GET("/api/v1/projects/{projectId}/findings/{findingId}", {
      params: { path: { projectId, findingId: findingId! } },
    })),
    enabled: !!findingId,
  });
}

function useFindingWrite<V>(projectId: string, fn: (v: V) => Promise<unknown>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["project", projectId, "findings"] });
      void qc.invalidateQueries({ queryKey: ["project", projectId, "finding"] });
      void qc.invalidateQueries({ queryKey: keys.project(projectId) });   // approved-finding count
    },
  });
}

export interface ReviewBody {
  findingId: string;
  version: number;
  note?: string;
}

export function useApprove(projectId: string) {
  return useFindingWrite(projectId, ({ findingId, version, note, acknowledgeUnverified }:
    ReviewBody & { acknowledgeUnverified?: boolean }) =>
    call(api.POST("/api/v1/projects/{projectId}/findings/{findingId}/approve", {
      params: { path: { projectId, findingId } }, body: { version, note, acknowledgeUnverified },
    })));
}

export function useReject(projectId: string) {
  return useFindingWrite(projectId, ({ findingId, version, note }: ReviewBody) =>
    call(api.POST("/api/v1/projects/{projectId}/findings/{findingId}/reject", {
      params: { path: { projectId, findingId } }, body: { version, note },
    })));
}

export function useRevise(projectId: string) {
  return useFindingWrite(projectId, ({ findingId, version, note, statement }: ReviewBody & { statement: string }) =>
    call(api.POST("/api/v1/projects/{projectId}/findings/{findingId}/revise", {
      params: { path: { projectId, findingId } }, body: { version, note, statement },
    })));
}

export function useBulkApprove(projectId: string) {
  return useFindingWrite(projectId, ({ items, note }: { items: { findingId: string; version: number }[]; note?: string }) =>
    call(api.POST("/api/v1/projects/{projectId}/findings/bulk-approve", {
      params: { path: { projectId } }, body: { items, note },
    })));
}

// ---- sources (Ch.20.11, Ch.24.4-24.5) ------------------------------------------------------------------------------

export function useSources(projectId: string, filters: { inclusion?: string; verificationStatus?: string }) {
  return useInfiniteQuery({
    queryKey: keys.sources(projectId, { ...filters }),
    queryFn: ({ pageParam }) => call(api.GET("/api/v1/projects/{projectId}/sources", {
      params: { path: { projectId }, query: { ...filters, cursor: pageParam, limit: 50 } },
    })),
    ...page,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
}

/** Sources an agent may cite (not excluded, not merged into another), for the Academic Writing form (Ch.12.10). */
export function useCitableSources(projectId: string, enabled: boolean) {
  const q = useQuery({
    queryKey: keys.sources(projectId, { citable: "1" }),
    queryFn: () => call(api.GET("/api/v1/projects/{projectId}/sources", {
      params: { path: { projectId }, query: { limit: 100 } },
    })),
    enabled,
    staleTime: 30_000,
  });
  return (q.data?.items ?? []).filter((s) => s.inclusion !== "EXCLUDED" && s.mergeStatus !== "MERGED")
    .map((s) => ({ sourceId: s.sourceId!, label: [s.authors?.[0], s.year ? `(${s.year})` : null, s.title]
      .filter(Boolean).join(" ") }));
}

export function useSource(projectId: string, sourceId: string | undefined) {
  return useQuery({
    queryKey: ["project", projectId, "source", sourceId ?? ""],
    queryFn: () => call(api.GET("/api/v1/projects/{projectId}/sources/{sourceId}", {
      params: { path: { projectId, sourceId: sourceId! } },
    })),
    enabled: !!sourceId,
    staleTime: 60_000,
  });
}

function useSourceWrite<V>(projectId: string, fn: (v: V) => Promise<unknown>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["project", projectId, "sources"] });
      void qc.invalidateQueries({ queryKey: ["project", projectId, "source"] });
    },
  });
}

export function useSetInclusion(projectId: string) {
  return useSourceWrite(projectId, ({ sourceId, inclusion }: { sourceId: string; inclusion: string }) =>
    call(api.PATCH("/api/v1/projects/{projectId}/sources/{sourceId}", {
      params: { path: { projectId, sourceId } }, body: { inclusion },
    })));
}

export function useDecideMerge(projectId: string) {
  return useSourceWrite(projectId, ({ sourceId, decision }: { sourceId: string; decision: "CONFIRM" | "DISMISS" }) =>
    call(api.POST("/api/v1/projects/{projectId}/sources/{sourceId}/merge", {
      params: { path: { projectId, sourceId } }, body: { decision },
    })));
}

// ---- search, passages -------------------------------------------------------------------------------------------

export function useSearch(projectId: string) {
  return useMutation({
    mutationFn: (body: { query: string; types?: string[]; limit?: number }) =>
      call(api.POST("/api/v1/projects/{projectId}/knowledge/search", { params: { path: { projectId } }, body })),
  });
}

/** One cited passage with its document, page and section (Ch.24.6). */
export function usePassage(projectId: string, chunkId: string | undefined) {
  return useQuery({
    queryKey: keys.passage(projectId, chunkId ?? ""),
    queryFn: () => call(api.GET("/api/v1/projects/{projectId}/chunks/{chunkId}", {
      params: { path: { projectId, chunkId: chunkId! } },
    })),
    enabled: !!chunkId,
    staleTime: 5 * 60_000,
  });
}

// ---- notes (Ch.20.11) ----------------------------------------------------------------------------------------------

export function useNotes(projectId: string) {
  return useInfiniteQuery({
    queryKey: keys.notes(projectId),
    queryFn: ({ pageParam }) => call(api.GET("/api/v1/projects/{projectId}/notes", {
      params: { path: { projectId }, query: { cursor: pageParam, limit: 50 } },
    })),
    ...page,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
}

export interface NoteBody {
  title: string;
  body: string;
  visibleToAgents: boolean;
}

function useNoteWrite<V>(projectId: string, fn: (v: V) => Promise<unknown>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: keys.notes(projectId) });
      void qc.invalidateQueries({ queryKey: keys.project(projectId) });
    },
  });
}

export function useCreateNote(projectId: string) {
  return useNoteWrite(projectId, (body: NoteBody) =>
    call(api.POST("/api/v1/projects/{projectId}/notes", { params: { path: { projectId } }, body })));
}

export function useUpdateNote(projectId: string) {
  return useNoteWrite(projectId, ({ noteId, ...body }: NoteBody & { noteId: string }) =>
    call(api.PATCH("/api/v1/projects/{projectId}/notes/{noteId}", { params: { path: { projectId, noteId } }, body })));
}

export function useDeleteNote(projectId: string) {
  return useNoteWrite(projectId, (noteId: string) =>
    call(api.DELETE("/api/v1/projects/{projectId}/notes/{noteId}", { params: { path: { projectId, noteId } } })));
}

// ---- handoffs (Ch.20.8, Ch.14) -------------------------------------------------------------------------------------

export function useHandoffs(projectId: string, status?: string, sourceExecutionId?: string) {
  return useQuery({
    queryKey: [...keys.handoffs(projectId, status), sourceExecutionId ?? ""],
    queryFn: () => call(api.GET("/api/v1/projects/{projectId}/handoffs", {
      params: { path: { projectId }, query: { status, sourceExecutionId, limit: 100 } },
    })),
  });
}

function useHandoffWrite<V, R>(projectId: string, fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["project", projectId, "handoffs"] });
      void qc.invalidateQueries({ queryKey: ["project", projectId, "executions"] });
    },
  });
}

export function useAcceptHandoff(projectId: string) {
  return useHandoffWrite(projectId, ({ handoffId, idempotencyKey, ...body }: {
    handoffId: string; idempotencyKey: string; conversationId: string; agentId?: string;
    input?: Record<string, unknown>;
  }) => call(api.POST("/api/v1/projects/{projectId}/handoffs/{handoffId}/accept", {
    params: { path: { projectId, handoffId }, header: { "Idempotency-Key": idempotencyKey } }, body,
  })));
}

export function useDeclineHandoff(projectId: string) {
  return useHandoffWrite(projectId, (handoffId: string) =>
    call(api.POST("/api/v1/projects/{projectId}/handoffs/{handoffId}/decline", {
      params: { path: { projectId, handoffId } },
    })));
}
