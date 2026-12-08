"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, call } from "@/lib/api-client/client";
import type { DocumentRow } from "@/lib/api-client/types";
import { keys } from "@/lib/query";

/** Statuses that are still moving: the library polls while any document has one (Ch.15.3). */
export const PROCESSING = new Set(["PENDING_UPLOAD", "UPLOADED", "PROCESSING"]);
/** Documents agents can read (Ch.17.3). */
export const USABLE = new Set(["READY", "PARTIAL"]);

const POLL_MS = 3000;

/** The project's documents, newest first. Up to 200 are listed; the composer offers the usable ones. */
export function useDocuments(projectId: string) {
  return useQuery({
    queryKey: keys.documents(projectId),
    queryFn: async () => {
      const items: DocumentRow[] = [];
      let cursor: string | undefined;
      do {
        const page = await call(api.GET("/api/v1/projects/{projectId}/documents", {
          params: { path: { projectId }, query: { cursor, limit: 100 } },
        }));
        items.push(...(page.items ?? []));
        cursor = page.nextCursor ?? undefined;
      } while (cursor && items.length < 200);
      return items;
    },
    refetchInterval: (q) => (q.state.data?.some((d) => PROCESSING.has(d.status ?? "")) ? POLL_MS : false),
  });
}

export function useDocumentStatus(projectId: string, documentId: string, enabled: boolean) {
  return useQuery({
    queryKey: keys.documentStatus(projectId, documentId),
    queryFn: () => call(api.GET("/api/v1/projects/{projectId}/documents/{documentId}/status", {
      params: { path: { projectId, documentId } },
    })),
    enabled,
  });
}

export function useDeleteDocument(projectId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (documentId: string) => call(api.DELETE("/api/v1/projects/{projectId}/documents/{documentId}", {
      params: { path: { projectId, documentId } },
    })),
    onSuccess: () => void qc.invalidateQueries({ queryKey: keys.documents(projectId) }),
  });
}

/**
 * Opens the PDF through a short-lived link (Ch.20.10), at `page` when given (Ch.24.6; browsers' PDF viewers honour
 * `#page=`). The tab is opened first, so pop-up blockers allow it.
 */
export async function openDocument(projectId: string, documentId: string, page?: number,
                                   versionNo?: number): Promise<void> {
  const tab = window.open("", "_blank");
  try {
    const { url } = await call(api.GET("/api/v1/projects/{projectId}/documents/{documentId}/content", {
      params: { path: { projectId, documentId }, query: { version: versionNo } },
    }));
    if (tab && url) {
      tab.opener = null;
      tab.location.href = page ? `${url}#page=${page}` : url;
    }
  } catch (e) {
    tab?.close();
    throw e;
  }
}
