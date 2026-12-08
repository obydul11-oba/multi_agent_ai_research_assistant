"use client";

import { useParams, usePathname, useRouter, useSearchParams } from "next/navigation";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { SelectField } from "@/components/ui/Field";
import { EmptyState, Loading, PageHeader } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import { useAgentName, useAgents } from "@/features/agents/api";
import { canEdit, useProject } from "@/features/projects/api";
import { useExecutions } from "./api";
import { RunDetails } from "./RunDetails";
import { STATUSES, statusLabel } from "./status";
import { StatusBadge } from "./StatusBadge";

/** Ch.21.2 #10 Execution monitor: history with filters (kept in the URL), and the selected run live. */
export function ExecutionMonitor() {
  const { id: projectId } = useParams<{ id: string }>();
  const params = useSearchParams();
  const router = useRouter();
  const pathname = usePathname();
  const agentId = params.get("agent") ?? undefined;
  const status = params.get("status") ?? undefined;
  const selected = params.get("run") ?? undefined;
  const project = useProject(projectId);
  const agents = useAgents();
  const agentName = useAgentName();
  const runs = useExecutions(projectId, { agentId, status });

  const setParam = (key: string, value: string | undefined) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value); else next.delete(key);
    router.replace(`${pathname}?${next.toString()}`, { scroll: false });
  };
  const items = runs.data?.pages.flatMap((p) => p.items ?? []) ?? [];

  return (
    <div>
      <PageHeader title="Runs" description="Every agent run in this project. Select one to follow it." />
      <div className="mb-4 flex flex-wrap gap-4">
        <div className="w-56">
          <SelectField label="Agent" value={agentId ?? ""} onChange={(e) => setParam("agent", e.target.value || undefined)}>
            <option value="">All agents</option>
            {agents.data?.items?.map((a) => <option key={a.agentId} value={a.agentId}>{a.name}</option>)}
          </SelectField>
        </div>
        <div className="w-56">
          <SelectField label="Status" value={status ?? ""} onChange={(e) => setParam("status", e.target.value || undefined)}>
            <option value="">All statuses</option>
            {STATUSES.map((s) => <option key={s} value={s}>{statusLabel(s)}</option>)}
          </SelectField>
        </div>
      </div>
      <div className="grid gap-6 lg:grid-cols-[minmax(0,1fr)_minmax(0,1.2fr)]">
        <div>
          {runs.isPending ? <Loading label="Loading runs…" />
            : runs.isError ? <Alert tone="error" title="Runs could not be loaded">{describe(runs.error)}</Alert>
            : items.length === 0 ? (
              <EmptyState title={agentId || status ? "No runs match these filters" : "No runs yet"}>
                Start an agent from Ask or Agents.
              </EmptyState>
            ) : (
              <>
                <ul className="divide-y divide-slate-200 rounded-md border border-slate-200 bg-white" aria-label="Runs">
                  {items.map((r) => {
                    const current = r.executionId === selected;
                    return (
                      <li key={r.executionId}>
                        <button type="button" aria-current={current ? "true" : undefined}
                                onClick={() => setParam("run", r.executionId)}
                                className={`flex w-full items-center justify-between gap-3 px-4 py-3 text-left text-sm
                                  hover:bg-slate-50 ${current ? "bg-indigo-50" : ""}`}>
                          <span>
                            <span className="block font-medium text-slate-900">{agentName(r.agentId)}</span>
                            <span className="text-xs text-slate-600">{r.createdAt ? new Date(r.createdAt).toLocaleString() : ""}</span>
                          </span>
                          <StatusBadge status={r.status} />
                        </button>
                      </li>
                    );
                  })}
                </ul>
                {runs.hasNextPage && (
                  <Button variant="secondary" className="mt-3" busy={runs.isFetchingNextPage}
                          onClick={() => void runs.fetchNextPage()}>
                    Load more
                  </Button>
                )}
              </>
            )}
        </div>
        <div className="rounded-md border border-slate-200 bg-white p-4">
          {selected
            ? <RunDetails key={selected} executionId={selected} editable={canEdit(project.data)}
                          onResumed={(id) => setParam("run", id)} />
            : <p className="text-sm text-slate-600">Select a run to see its timeline, cost and controls.</p>}
        </div>
      </div>
    </div>
  );
}
