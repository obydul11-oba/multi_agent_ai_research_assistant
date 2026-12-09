"use client";

import Link from "next/link";
import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { TextArea } from "@/components/ui/Field";
import { Loading } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import type { Execution } from "@/lib/api-client/types";
import { keys } from "@/lib/query";
import { useExecutionEvents, type StageEvent } from "@/lib/sse/useExecutionEvents";
import { useAgentName } from "@/features/agents/api";
import { workspaceHref } from "@/features/conversations/api";
import { useAnswerExecution, useCancelExecution, useExecution, useRefreshWhenFinished, useResumeExecution, useTimeline } from "./api";
import { ExecutionTimeline } from "./ExecutionTimeline";
import { formatCost, isActive, stageLabel } from "./status";
import { StatusBadge } from "./StatusBadge";

/**
 * One run, live (Ch.21.2 #10): status, current stage, spend, the question waiting for an answer, cancel and resume,
 * and the timeline. Used by the execution monitor and the workspace's context panel.
 */
export function RunDetails({ executionId, editable, onResumed, showConversationLink = true, compact = false }: {
  executionId: string;
  editable: boolean;
  onResumed?: (newExecutionId: string) => void;
  showConversationLink?: boolean;
  compact?: boolean;
}) {
  const run = useExecution(executionId);
  const timeline = useTimeline(executionId, isActive(run.data?.status));
  const agentName = useAgentName();
  const stage = useQuery<StageEvent | null>({
    queryKey: keys.stage(executionId),
    queryFn: () => null,
    staleTime: Infinity,
    enabled: false,
  });
  useExecutionEvents(isActive(run.data?.status) ? executionId : undefined);
  useRefreshWhenFinished(run.data);

  if (run.isPending) return <Loading label="Loading the run…" />;
  if (run.isError) return <Alert tone="error" title="The run could not be loaded">{describe(run.error)}</Alert>;
  const e = run.data;
  const usage = timeline.data?.usage;
  return (
    <section aria-label="Run details" className="space-y-4">
      <div className="flex flex-wrap items-center gap-2">
        <h2 className={compact ? "text-sm font-semibold" : "text-lg font-semibold"}>{agentName(e.agentId)}</h2>
        <StatusBadge status={e.status} />
        {e.cancelRequested && isActive(e.status) && <span className="text-xs text-slate-600">Cancelling…</span>}
      </div>
      {isActive(e.status) && stage.data?.name && (
        <p role="status" className="text-sm text-slate-700">Now: {stageLabel(stage.data.name)}</p>
      )}
      <dl className="grid grid-cols-2 gap-x-4 gap-y-1 text-sm">
        <dt className="text-slate-600">Started</dt><dd>{when(e.startedAt ?? e.createdAt)}</dd>
        {e.finishedAt && <><dt className="text-slate-600">Finished</dt><dd>{when(e.finishedAt)}</dd></>}
        <dt className="text-slate-600">Attempts</dt><dd>{e.attemptCount ?? 0}</dd>
        <dt className="text-slate-600">Cost</dt>
        <dd>{usage ? `${formatCost(usage.costMicroUsd)} (${count(usage.llmCalls, "model call")}, ${count(usage.toolCalls, "tool call")})` : "…"}</dd>
      </dl>
      {e.status === "FAILED" && e.error && (
        <Alert tone="error" title="The run failed">{e.error.message ?? e.error.code}</Alert>
      )}
      {e.status === "WAITING_FOR_USER" && <Question execution={e} editable={editable} />}
      <Controls execution={e} editable={editable} onResumed={onResumed} />
      {e.status === "COMPLETED" && e.output && <OutputSummary execution={e} />}
      {e.status === "COMPLETED" && e.output && e.projectId && (
        <p className="text-sm">
          <Link className="font-medium text-indigo-800 underline" href={`/projects/${e.projectId}/executions/${e.executionId}`}>
            Open the full result
          </Link>
        </p>
      )}
      {showConversationLink && e.projectId && e.agentId && e.conversationId && (
        <p className="text-sm">
          <Link className="text-indigo-800 underline" href={workspaceHref(e.projectId, e.agentId, e.conversationId)}>
            Open the conversation
          </Link>
        </p>
      )}
      <div>
        <h3 className="mb-2 text-sm font-semibold text-slate-900">Timeline</h3>
        {timeline.isPending ? <Loading label="Loading the timeline…" />
          : timeline.isError ? <p className="text-sm text-red-700">{describe(timeline.error)}</p>
          : <ExecutionTimeline events={timeline.data.events ?? []} truncated={timeline.data.truncated} />}
      </div>
    </section>
  );
}

const count = (n: number | undefined, noun: string) => `${n ?? 0} ${n === 1 ? noun : `${noun}s`}`;

function when(iso?: string) {
  return iso ? new Date(iso).toLocaleString() : "–";
}

function Question({ execution, editable }: { execution: Execution; editable: boolean }) {
  const [answer, setAnswer] = useState("");
  const [error, setError] = useState<string | null>(null);
  const send = useAnswerExecution(execution);
  const question = typeof execution.pendingQuestion?.question === "string" ? execution.pendingQuestion.question : "";
  return (
    <div className="space-y-2 rounded-md border border-amber-300 bg-amber-50 p-3">
      <p className="text-sm font-semibold text-amber-950">The agent needs your answer</p>
      <p className="text-sm text-amber-950"><span className="font-medium">Agent-generated question:</span> {question}</p>
      {editable ? (
        <form className="space-y-2" onSubmit={(ev) => {
          ev.preventDefault();
          const text = answer.trim();
          if (!text) return setError("Write an answer first.");
          setError(null);
          send.mutate(text, { onError: (err) => setError(describe(err)), onSuccess: () => setAnswer("") });
        }}>
          <TextArea label="Your answer" value={answer} maxLength={4000} error={error ?? undefined}
                    onChange={(ev) => setAnswer(ev.target.value)} />
          <Button type="submit" busy={send.isPending}>Send answer</Button>
        </form>
      ) : <p className="text-sm text-amber-950">An editor of this project can answer it.</p>}
    </div>
  );
}

function Controls({ execution, editable, onResumed }: {
  execution: Execution; editable: boolean; onResumed?: (id: string) => void;
}) {
  const cancel = useCancelExecution(execution);
  const resume = useResumeExecution(execution);
  const [error, setError] = useState<string | null>(null);
  if (!editable) return null;
  const canCancel = isActive(execution.status) && !execution.cancelRequested;
  const canResume = execution.status === "FAILED";
  if (!canCancel && !canResume) return null;
  return (
    <div className="space-y-2">
      <div className="flex gap-2">
        {canCancel && (
          <Button variant="secondary" busy={cancel.isPending}
                  onClick={() => cancel.mutate(undefined, { onError: (err) => setError(describe(err)) })}>
            Cancel run
          </Button>
        )}
        {canResume && (
          <Button busy={resume.isPending} onClick={() => resume.mutate(crypto.randomUUID(), {
            onError: (err) => setError(describe(err)),
            onSuccess: (r) => r.executionId && onResumed?.(r.executionId),
          })}>
            Resume as a new run
          </Button>
        )}
      </div>
      {error && <p role="alert" className="text-sm text-red-700">{error}</p>}
    </div>
  );
}

/** The run's summary as plain text; claims, evidence and export are on the result screen. */
function OutputSummary({ execution }: { execution: Execution }) {
  const payload = (execution.output?.payload ?? {}) as Record<string, unknown>;
  const summary = typeof payload.summary === "string" ? payload.summary : undefined;
  const claims = Array.isArray(payload.claims) ? payload.claims.length : undefined;
  return (
    <div className="space-y-1 rounded-md border border-slate-200 bg-slate-50 p-3 text-sm">
      <p className="font-semibold text-slate-900">Result</p>
      {summary && <p className="whitespace-pre-wrap text-slate-800">{summary}</p>}
      {claims !== undefined && <p className="text-slate-600">{claims} {claims === 1 ? "claim" : "claims"} for review.</p>}
    </div>
  );
}
