"use client";

import Link from "next/link";
import { useParams, useSearchParams } from "next/navigation";
import { useState } from "react";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { Loading } from "@/components/ui/Status";
import { ApiError, describe } from "@/lib/api-client/client";
import type { AgentDetail, DocumentRow, ExecutionSummary, Message } from "@/lib/api-client/types";
import { useAgent } from "@/features/agents/api";
import { useStartConversation } from "@/features/agents/useStartConversation";
import { useConversation, useConversations, useMessages, workspaceHref } from "@/features/conversations/api";
import { USABLE, useDocuments } from "@/features/documents/api";
import { useExecutions } from "@/features/executions/api";
import { RunDetails } from "@/features/executions/RunDetails";
import { isActive } from "@/features/executions/status";
import { StatusBadge } from "@/features/executions/StatusBadge";
import { canEdit, useProject } from "@/features/projects/api";
import { useRecommendation } from "@/features/recommendations/api";
import { Composer } from "./Composer";

/**
 * Ch.21.2 #6 / Ch.21.3 Agent workspace. Left: conversations with this agent. Centre: messages, runs and the composer.
 * Right: the context panel — what the agent may read, and the selected run's status timeline.
 */
export function WorkspacePage() {
  const { id: projectId, agentId: rawAgentId, conversationId } =
    useParams<{ id: string; agentId: string; conversationId: string }>();
  const agentId = decodeURIComponent(rawAgentId);
  const params = useSearchParams();
  const project = useProject(projectId);
  const agent = useAgent(agentId);
  const conversation = useConversation(conversationId);
  const runs = useExecutions(projectId, { conversationId });
  const docs = useDocuments(projectId);
  const [selected, setSelected] = useState<string | undefined>();

  const runList = runs.data?.pages.flatMap((p) => p.items ?? []) ?? [];
  const latest = runList[0];
  const shownRun = selected ?? latest?.executionId;
  const editable = canEdit(project.data);

  if (conversation.isError) {
    const missing = conversation.error instanceof ApiError && conversation.error.status === 404;
    return <Alert tone="error" title={missing ? "Conversation not found" : "The conversation could not be loaded"}>
      {missing ? "It does not exist, or it belongs to someone else." : describe(conversation.error)}
    </Alert>;
  }
  if (conversation.data && conversation.data.agentId !== agentId) {
    return <Alert tone="error" title="This conversation belongs to another agent">
      <Link className="underline" href={workspaceHref(projectId, conversation.data.agentId!, conversationId)}>Open it</Link>
    </Alert>;
  }
  return (
    <div className="grid gap-6 xl:grid-cols-[14rem_minmax(0,1fr)_20rem]">
      <ConversationList projectId={projectId} agentId={agentId} agentName={agent.data?.name ?? agentId}
                        currentId={conversationId} editable={editable} />
      <section aria-labelledby="thread-title" className="min-w-0 space-y-4">
        <div>
          <p className="text-sm text-slate-600">{agent.data?.name ?? agentId}</p>
          <h1 id="thread-title" className="text-xl font-semibold text-slate-900">{conversation.data?.title ?? " "}</h1>
        </div>
        <MessageThread conversationId={conversationId} runs={runList} documents={docs.data ?? []}
                       onSelectRun={setSelected} selectedRun={shownRun} />
        {!editable ? (
          project.data && <Alert tone="info" title="Read-only">{project.data.status === "ARCHIVED"
            ? "This project is archived." : "Viewers cannot start runs."}</Alert>
        ) : agent.isPending ? <Loading label="Loading the agent's form…" />
          : agent.isError ? <Alert tone="error" title="The agent could not be loaded">{describe(agent.error)}</Alert>
          : <ComposerWithPrefill projectId={projectId} conversationId={conversationId} agent={agent.data}
                                 documents={(docs.data ?? []).filter((d) => USABLE.has(d.status ?? ""))
                                   .map((d) => ({ documentId: d.documentId!, filename: d.filename ?? "", status: d.status ?? "" }))}
                                 busyRun={isActive(latest?.status)} requestId={params.get("request") ?? undefined}
                                 recommendationId={params.get("rec") ?? undefined}
                                 onStarted={(id) => setSelected(id)} />}
      </section>
      <ContextPanel agent={agent.data} runId={shownRun} editable={editable} onResumed={setSelected} />
    </div>
  );
}

/** Waits for the recommendation (when the person came from Ask) so its text can prefill the main field once. */
function ComposerWithPrefill(props: Omit<React.ComponentProps<typeof Composer>, "prefill"> & { requestId?: string }) {
  const { requestId, ...rest } = props;
  const rec = useRecommendation(props.projectId, requestId);
  if (requestId && rec.isPending) return <Loading label="Loading your request…" />;
  return <Composer key={props.conversationId} {...rest} prefill={rec.data?.requestText} />;
}

function ConversationList({ projectId, agentId, agentName, currentId, editable }: {
  projectId: string; agentId: string; agentName: string; currentId: string; editable: boolean;
}) {
  const list = useConversations(projectId);
  const start = useStartConversation(projectId);
  const mine = (list.data?.pages.flatMap((p) => p.items ?? []) ?? []).filter((c) => c.agentId === agentId);
  return (
    <nav aria-label={`Conversations with ${agentName}`} className="space-y-3">
      <h2 className="text-sm font-semibold text-slate-900">Conversations</h2>
      {editable && (
        <Button variant="secondary" className="w-full" busy={start.isPending}
                onClick={() => start.start(agentId, agentName)}>
          New conversation
        </Button>
      )}
      {list.isPending ? <Loading /> : (
        <ul className="space-y-0.5">
          {mine.map((c) => (
            <li key={c.id}>
              <Link href={workspaceHref(projectId, agentId, c.id!)} aria-current={c.id === currentId ? "page" : undefined}
                    className={`block truncate rounded-md px-2 py-1.5 text-sm ${c.id === currentId
                      ? "bg-indigo-50 font-medium text-indigo-900" : "text-slate-700 hover:bg-slate-100"}`}>
                {c.title}
              </Link>
            </li>
          ))}
        </ul>
      )}
    </nav>
  );
}

/** Ch.21.4 MessageThread > MessageItem | ExecutionCard. Runs without a reply yet appear as cards after the messages. */
function MessageThread({ conversationId, runs, documents, onSelectRun, selectedRun }: {
  conversationId: string; runs: ExecutionSummary[]; documents: DocumentRow[];
  onSelectRun: (id: string) => void; selectedRun?: string;
}) {
  const { messages, isPending, isError, error } = useMessages(conversationId);
  if (isPending) return <Loading label="Loading messages…" />;
  if (isError) return <Alert tone="error" title="Messages could not be loaded">{describe(error)}</Alert>;
  const replied = new Set(messages.map((m) => m.executionId).filter(Boolean));
  const pending = runs.filter((r) => !replied.has(r.executionId)).reverse();
  if (messages.length === 0 && pending.length === 0) {
    return <p className="text-sm text-slate-600">No messages yet. Fill in the form below to give the agent its task.</p>;
  }
  const names = new Map(documents.map((d) => [d.documentId, d.filename]));
  return (
    <ol aria-label="Messages" className="space-y-3">
      {messages.map((m) => <MessageItem key={m.id} message={m} names={names} runs={runs}
                                        onSelectRun={onSelectRun} selectedRun={selectedRun} />)}
      {pending.map((r) => (
        <li key={r.executionId}>
          <ExecutionCard run={r} onSelect={onSelectRun} selected={r.executionId === selectedRun} />
        </li>
      ))}
    </ol>
  );
}

function MessageItem({ message: m, names, runs, onSelectRun, selectedRun }: {
  message: Message; names: Map<string | undefined, string | undefined>; runs: ExecutionSummary[];
  onSelectRun: (id: string) => void; selectedRun?: string;
}) {
  const fromAgent = m.authorType === "AGENT";
  const attachments = (m.attachments ?? []).map((a) => String((a as { documentId?: string }).documentId ?? ""));
  const run = runs.find((r) => r.executionId === m.executionId);
  return (
    <li className={`rounded-lg border p-3 text-sm ${fromAgent ? "border-slate-200 bg-white" : "border-indigo-100 bg-indigo-50"}`}>
      <p className="mb-1 text-xs font-medium text-slate-600">
        {fromAgent ? "Agent (generated)" : m.authorType === "SYSTEM" ? "System" : "You"}
        {m.createdAt && <time className="ml-2 font-normal" dateTime={m.createdAt}>{new Date(m.createdAt).toLocaleString()}</time>}
      </p>
      <p className="whitespace-pre-wrap text-slate-900">{m.content}</p>
      {attachments.length > 0 && (
        <p className="mt-2 text-xs text-slate-700">
          Documents: {attachments.map((id) => names.get(id) ?? "a document").join(", ")}
        </p>
      )}
      {m.executionId && (
        <div className="mt-2">
          <ExecutionCard run={run ?? { executionId: m.executionId }} onSelect={onSelectRun}
                         selected={m.executionId === selectedRun} />
        </div>
      )}
    </li>
  );
}

function ExecutionCard({ run, onSelect, selected }: {
  run: Partial<ExecutionSummary>; onSelect: (id: string) => void; selected: boolean;
}) {
  return (
    <div className="flex items-center justify-between gap-2 rounded-md border border-slate-200 bg-slate-50 px-3 py-2">
      <span className="flex items-center gap-2 text-sm">
        Run {run.status && <StatusBadge status={run.status} />}
      </span>
      <Button variant="ghost" aria-pressed={selected} onClick={() => onSelect(run.executionId!)}>
        {selected ? "Shown in panel" : "Show details"}
      </Button>
    </div>
  );
}

/** Ch.21.4 ContextPanel > ExecutionTimeline (SourceList and EvidenceDrawer come with the result viewer, U17). */
function ContextPanel({ agent, runId, editable, onResumed }: {
  agent?: AgentDetail; runId?: string; editable: boolean; onResumed: (id: string) => void;
}) {
  return (
    <aside aria-label="Context" className="space-y-6">
      <section>
        <h2 className="text-sm font-semibold text-slate-900">What the agent may use</h2>
        {agent ? (
          <ul className="mt-1 list-disc pl-5 text-sm text-slate-700">
            {(agent.tools ?? []).map((t) => <li key={t}>{toolText(t)}</li>)}
            {(agent.tools ?? []).length === 0 && <li>Only what you write here</li>}
          </ul>
        ) : <p className="text-sm text-slate-600">…</p>}
        <p className="mt-1 text-xs text-slate-600">Documents are read only when you choose them in the form.</p>
      </section>
      <section className="rounded-md border border-slate-200 bg-white p-3">
        {runId
          ? <RunDetails key={runId} executionId={runId} editable={editable} onResumed={onResumed}
                        showConversationLink={false} compact />
          : <p className="text-sm text-slate-600">Runs in this conversation appear here.</p>}
      </section>
    </aside>
  );
}

const TOOL_TEXT: Record<string, string> = {
  knowledge_search: "Search this project's documents",
  pdf_reader: "Read pages of chosen documents",
  academic_search: "Search scholarly databases",
  citation_lookup: "Check citations",
  web_search: "Search the web",
  doi_validator: "Check DOIs against registries",
  reference_formatter: "Format references",
};

function toolText(id: string): string {
  return TOOL_TEXT[id] ?? id.replace(/_/g, " ");
}
