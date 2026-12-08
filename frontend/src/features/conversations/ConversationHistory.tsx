"use client";

import Link from "next/link";
import { useParams } from "next/navigation";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { EmptyState, Loading, PageHeader } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import type { Conversation } from "@/lib/api-client/types";
import { useAgentName } from "@/features/agents/api";
import { useConversations, workspaceHref } from "./api";

/** Ch.21.2 #7 Conversation history: your threads in this project, grouped by agent, most recent first. */
export function ConversationHistory() {
  const { id: projectId } = useParams<{ id: string }>();
  const list = useConversations(projectId);
  const agentName = useAgentName();
  const items = list.data?.pages.flatMap((p) => p.items ?? []) ?? [];
  const groups = new Map<string, Conversation[]>();
  for (const c of items) groups.set(c.agentId ?? "", [...(groups.get(c.agentId ?? "") ?? []), c]);

  return (
    <div className="max-w-4xl">
      <PageHeader title="Conversations" description="Your threads with each agent. Only you can see your conversations." />
      {list.isPending ? <Loading label="Loading conversations…" />
        : list.isError ? <Alert tone="error" title="Conversations could not be loaded">{describe(list.error)}</Alert>
        : items.length === 0 ? (
          <EmptyState title="No conversations yet">
            Start one from <Link className="underline" href={`/projects/${projectId}/ask`}>Ask</Link> or{" "}
            <Link className="underline" href={`/projects/${projectId}/agents`}>Agents</Link>.
          </EmptyState>
        ) : (
          <div className="space-y-6">
            {[...groups.entries()].map(([agentId, conversations]) => (
              <section key={agentId} aria-labelledby={`group-${agentId}`}>
                <h2 id={`group-${agentId}`} className="mb-2 text-sm font-semibold text-slate-900">{agentName(agentId)}</h2>
                <ul className="divide-y divide-slate-200 rounded-md border border-slate-200 bg-white">
                  {conversations.map((c) => (
                    <li key={c.id} className="flex items-center justify-between gap-4 px-4 py-3 text-sm">
                      <Link className="font-medium text-indigo-800 underline-offset-2 hover:underline"
                            href={workspaceHref(projectId, agentId, c.id!)}>{c.title}</Link>
                      <span className="shrink-0 text-xs text-slate-600">
                        {c.messageCount ?? 0} {c.messageCount === 1 ? "message" : "messages"}
                        {c.updatedAt && <> · {new Date(c.updatedAt).toLocaleDateString()}</>}
                      </span>
                    </li>
                  ))}
                </ul>
              </section>
            ))}
            {list.hasNextPage && (
              <Button variant="secondary" busy={list.isFetchingNextPage} onClick={() => void list.fetchNextPage()}>
                Load more
              </Button>
            )}
          </div>
        )}
    </div>
  );
}
