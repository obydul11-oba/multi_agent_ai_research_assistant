"use client";

import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect } from "react";
import { api, call } from "@/lib/api-client/client";
import type { Conversation, Message } from "@/lib/api-client/types";
import { keys } from "@/lib/query";

/** The user's own conversations in a project, most recently active first (Ch.20.9). */
export function useConversations(projectId: string) {
  return useInfiniteQuery({
    queryKey: keys.conversations(projectId),
    queryFn: ({ pageParam }) => call(api.GET("/api/v1/projects/{projectId}/conversations", {
      params: { path: { projectId }, query: { cursor: pageParam, limit: 50 } },
    })),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
}

export function useConversation(conversationId: string) {
  return useQuery({
    queryKey: keys.conversation(conversationId),
    queryFn: () => call(api.GET("/api/v1/conversations/{conversationId}", {
      params: { path: { conversationId } },
    })),
  });
}

/** Every message of a conversation, oldest first; later pages are fetched as soon as the first arrives. */
export function useMessages(conversationId: string) {
  const q = useInfiniteQuery({
    queryKey: keys.messages(conversationId),
    queryFn: ({ pageParam }) => call(api.GET("/api/v1/conversations/{conversationId}/messages", {
      params: { path: { conversationId }, query: { cursor: pageParam, limit: 100 } },
    })),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
  const { hasNextPage, isFetchingNextPage, fetchNextPage } = q;
  useEffect(() => {
    if (hasNextPage && !isFetchingNextPage) void fetchNextPage();
  }, [hasNextPage, isFetchingNextPage, fetchNextPage]);
  const messages: Message[] = q.data?.pages.flatMap((p) => p.items ?? []) ?? [];
  return { ...q, messages };
}

export function useCreateConversation(projectId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: { agentId: string; title: string }) =>
      call(api.POST("/api/v1/projects/{projectId}/conversations", { params: { path: { projectId } }, body })),
    onSuccess: (c: Conversation) => {
      if (c.id) qc.setQueryData(keys.conversation(c.id), c);
      void qc.invalidateQueries({ queryKey: keys.conversations(projectId) });
    },
  });
}

export function usePostMessage(conversationId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: { content: string; attachments?: { documentId: string }[] }) =>
      call(api.POST("/api/v1/conversations/{conversationId}/messages", {
        params: { path: { conversationId } }, body,
      })),
    onSuccess: () => void qc.invalidateQueries({ queryKey: keys.messages(conversationId) }),
  });
}

/** A conversation title from the person's words: the first line, cut at a word boundary. */
export function titleFrom(text: string, fallback: string): string {
  const line = text.trim().split("\n")[0]?.trim() ?? "";
  if (!line) return fallback;
  if (line.length <= 80) return line;
  const cut = line.slice(0, 80);
  return `${cut.slice(0, Math.max(cut.lastIndexOf(" "), 40))}…`;
}

export function workspaceHref(projectId: string, agentId: string, conversationId: string): string {
  return `/projects/${projectId}/agents/${encodeURIComponent(agentId)}/c/${conversationId}`;
}
