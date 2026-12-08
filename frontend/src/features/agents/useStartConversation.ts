"use client";

import { useRouter } from "next/navigation";
import { titleFrom, useCreateConversation, workspaceHref } from "@/features/conversations/api";

/**
 * Opens a new conversation with an agent and goes to its workspace (Ch.21.1). Nothing runs yet: the run starts only
 * when the person submits the composer. `query` carries a recommendation to the workspace.
 */
export function useStartConversation(projectId: string) {
  const router = useRouter();
  const create = useCreateConversation(projectId);
  const start = (agentId: string, agentName: string, text = "", query?: Record<string, string>) =>
    create.mutate({ agentId, title: titleFrom(text, `${agentName} conversation`) }, {
      onSuccess: (c) => {
        const qs = query ? `?${new URLSearchParams(query).toString()}` : "";
        router.push(workspaceHref(projectId, agentId, c.id!) + qs);
      },
    });
  return { start, isPending: create.isPending, error: create.error, variables: create.variables };
}
