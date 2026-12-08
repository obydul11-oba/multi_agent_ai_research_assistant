"use client";

import { useParams } from "next/navigation";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { EmptyState, Loading, PageHeader } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import type { AgentDetail, AgentSummary, Prerequisite } from "@/lib/api-client/types";
import { canEdit, useProject } from "@/features/projects/api";
import { useAgentDetails, useAgents } from "./api";
import { isBlocking, prerequisiteText } from "./labels";
import { useStartConversation } from "./useStartConversation";

/** Ch.21.2 #4 Agent directory: enabled agents with capabilities and prerequisites. Disabled agents are not listed. */
export function AgentDirectory() {
  const { id: projectId } = useParams<{ id: string }>();
  const project = useProject(projectId);
  const agents = useAgents();
  const items = agents.data?.items ?? [];
  const details = useAgentDetails(items.map((a) => a.agentId!));
  const start = useStartConversation(projectId);
  const editable = canEdit(project.data);

  return (
    <div className="max-w-5xl">
      <PageHeader title="Agents" description="Each agent does one kind of research task. Start a conversation to give it a task." />
      {start.error && <div className="mb-4"><Alert tone="error" title="The conversation could not be started">{describe(start.error)}</Alert></div>}
      {agents.isPending ? <Loading label="Loading agents…" />
        : agents.isError ? <Alert tone="error" title="Agents could not be loaded">{describe(agents.error)}</Alert>
        : items.length === 0 ? <EmptyState title="No agents are available" />
        : (
          <ul className="grid gap-4 md:grid-cols-2" aria-label="Agents">
            {items.map((a, i) => (
              <AgentCard key={a.agentId} agent={a} detail={details[i]?.data} editable={editable}
                         busy={start.isPending && start.variables?.agentId === a.agentId}
                         onStart={() => start.start(a.agentId!, a.name ?? a.agentId!)} />
            ))}
          </ul>
        )}
    </div>
  );
}

function AgentCard({ agent, detail, editable, busy, onStart }: {
  agent: AgentSummary; detail?: AgentDetail; editable: boolean; busy: boolean; onStart: () => void;
}) {
  const prerequisites = (detail?.prerequisites ?? []) as Prerequisite[];
  return (
    <li className="flex flex-col rounded-lg border border-slate-200 bg-white p-4">
      <h2 className="font-semibold text-slate-900">{agent.name}</h2>
      <p className="mt-1 text-sm text-slate-700">{agent.description}</p>
      {(agent.capabilities ?? []).length > 0 && (
        <>
          <h3 className="mt-3 text-xs font-semibold tracking-wide text-slate-600 uppercase">Can</h3>
          <ul className="mt-1 flex flex-wrap gap-1">
            {agent.capabilities!.map((c) => (
              <li key={c} className="rounded bg-slate-100 px-2 py-0.5 text-xs text-slate-800">{c}</li>
            ))}
          </ul>
        </>
      )}
      <h3 className="mt-3 text-xs font-semibold tracking-wide text-slate-600 uppercase">Needs</h3>
      {detail === undefined ? <p className="text-sm text-slate-600">…</p>
        : prerequisites.length === 0 ? <p className="text-sm text-slate-700">Nothing in advance.</p>
        : (
          <ul className="mt-1 list-disc pl-5 text-sm text-slate-700">
            {prerequisites.map((p, i) => (
              <li key={i}>{prerequisiteText(p)}{isBlocking(p) ? "" : " (recommended)"}</li>
            ))}
          </ul>
        )}
      <div className="mt-4 flex-1 content-end">
        {editable
          ? <Button busy={busy} onClick={onStart}>Start a conversation<span className="sr-only"> with {agent.name}</span></Button>
          : <p className="text-xs text-slate-600">Viewers cannot start agents.</p>}
      </div>
    </li>
  );
}
