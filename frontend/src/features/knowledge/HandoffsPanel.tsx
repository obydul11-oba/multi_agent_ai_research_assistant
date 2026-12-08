"use client";

import Link from "next/link";
import { useReadyDataFiles } from "@/features/data/api";
import { useRouter } from "next/navigation";
import { useMemo, useState } from "react";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { SelectField } from "@/components/ui/Field";
import { EmptyState, Loading } from "@/components/ui/Status";
import { ApiError, describe } from "@/lib/api-client/client";
import type { Handoff } from "@/lib/api-client/types";
import { buildInput, fieldsOf, valuesFromInput, type FieldErrors, type FormValues } from "@/lib/schema-form/model";
import { humanize, SchemaForm } from "@/lib/schema-form/SchemaForm";
import { useAgent, useAgentName, useAgents } from "@/features/agents/api";
import { useCreateConversation, workspaceHref } from "@/features/conversations/api";
import { USABLE, useDocuments } from "@/features/documents/api";
import { useAcceptHandoff, useCitableSources, useDeclineHandoff, useHandoffs } from "./api";

const STATUS_TEXT: Record<string, string> = {
  PROPOSED: "Waiting for you", ACCEPTED: "Accepted", DECLINED: "Declined", EXPIRED: "Expired",
};

const ERRORS: Record<string, string> = {
  HANDOFF_CLOSED: "This suggestion was already decided or has expired.",
  NO_SUGGESTED_AGENT: "Choose an agent to run this follow-up.",
  INPUT_INVALID: "The agent did not accept this input. Check the fields and try again.",
};
const why = (e: unknown) => (e instanceof ApiError && ERRORS[e.code] ? ERRORS[e.code] : describe(e));

/**
 * Ch.14 / Ch.21.4 HandoffInbox: follow-up work a run suggested. Nothing runs until a person accepts it, after
 * checking (and if needed editing) the input the agent proposed.
 */
export function HandoffsPanel({ projectId, editable, params, setParam }: {
  projectId: string; editable: boolean; params: URLSearchParams; setParam: (k: string, v: string | undefined) => void;
}) {
  const show = params.get("handoffs") ?? "PROPOSED";
  const from = params.get("from") ?? undefined;
  const list = useHandoffs(projectId, show === "ALL" ? undefined : show, from);
  const items = list.data?.items ?? [];
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-4">
        <div className="w-48">
          <SelectField label="Show" value={show} onChange={(e) => setParam("handoffs", e.target.value)}>
            <option value="PROPOSED">Waiting for you</option>
            <option value="ALL">All</option>
          </SelectField>
        </div>
        {from && <Button variant="ghost" onClick={() => setParam("from", undefined)}>Show every run’s suggestions</Button>}
      </div>
      {list.isPending ? <Loading label="Loading suggestions…" />
        : list.isError ? <Alert tone="error" title="Suggestions could not be loaded">{describe(list.error)}</Alert>
        : items.length === 0 ? <EmptyState title="No follow-up suggestions">Agents suggest follow-up work here when a run finds a next step.</EmptyState>
        : (
          <ul className="space-y-3" aria-label="Follow-up suggestions">
            {items.map((h) => <HandoffCard key={h.handoffId} projectId={projectId} handoff={h} editable={editable} />)}
          </ul>
        )}
    </div>
  );
}

function HandoffCard({ projectId, handoff: h, editable }: { projectId: string; handoff: Handoff; editable: boolean }) {
  const agentName = useAgentName();
  const decline = useDeclineHandoff(projectId);
  const [reviewing, setReviewing] = useState(false);
  const open = h.status === "PROPOSED";
  return (
    <li className="rounded-md border border-slate-200 bg-white p-3 text-sm">
      <div className="flex flex-wrap items-center gap-2">
        <h3 className="font-medium text-slate-900">{capability(h.neededCapability) || "Follow-up"}</h3>
        <span className="rounded bg-slate-100 px-2 py-0.5 text-xs text-slate-700">{STATUS_TEXT[h.status ?? ""] ?? h.status}</span>
      </div>
      {h.reason && (
        <p className="mt-1 text-slate-800">
          <span className="font-medium">{h.reasonIsAgentGenerated === false ? "Reason:" : "Agent-generated reason:"}</span> {h.reason}
        </p>
      )}
      <dl className="mt-2 grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-xs text-slate-700">
        <dt>Suggested by</dt>
        <dd>
          {agentName(h.sourceAgentId)}
          {h.sourceExecutionId && <> · <Link className="text-indigo-800 underline"
                                            href={`/projects/${projectId}/executions/${h.sourceExecutionId}`}>its result</Link></>}
        </dd>
        <dt>Suggested agent</dt><dd>{h.suggestedAgentId ? agentName(h.suggestedAgentId) : "None: you choose"}</dd>
        {open && h.expiresAt && <><dt>Expires</dt><dd>{new Date(h.expiresAt).toLocaleString()}</dd></>}
        {h.targetExecutionId && <><dt>Started</dt><dd>
          <Link className="text-indigo-800 underline" href={`/projects/${projectId}/executions/${h.targetExecutionId}`}>The follow-up run</Link>
        </dd></>}
      </dl>
      {open && editable && !reviewing && (
        <div className="mt-2 flex gap-2">
          <Button className="px-2 py-1 text-xs" onClick={() => setReviewing(true)}>Review and start</Button>
          <Button variant="secondary" className="px-2 py-1 text-xs" busy={decline.isPending}
                  onClick={() => decline.mutate(h.handoffId!)}>Decline</Button>
        </div>
      )}
      {decline.isError && <p role="alert" className="mt-1 text-xs text-red-700">{why(decline.error)}</p>}
      {reviewing && <AcceptForm projectId={projectId} handoff={h} onCancel={() => setReviewing(false)} />}
    </li>
  );
}

function AcceptForm({ projectId, handoff: h, onCancel }: { projectId: string; handoff: Handoff; onCancel: () => void }) {
  const agents = useAgents();
  const candidates = (agents.data?.items ?? []).filter((a) => a.capabilities?.includes(h.neededCapability ?? ""));
  const [agentId, setAgentId] = useState(h.suggestedAgentId ?? "");
  const agent = useAgent(agentId || undefined);
  return (
    <div className="mt-3 space-y-3 border-t border-slate-200 pt-3">
      {!h.suggestedAgentId && (
        <SelectField label="Agent to run it" value={agentId} onChange={(e) => setAgentId(e.target.value)}
                     hint={candidates.length === 0 && agents.isSuccess ? "No enabled agent offers this capability." : undefined}>
          <option value="">Choose an agent</option>
          {candidates.map((a) => <option key={a.agentId} value={a.agentId}>{a.name}</option>)}
        </SelectField>
      )}
      {!agentId ? <Button variant="ghost" onClick={onCancel}>Cancel</Button>
        : agent.isPending ? <Loading label="Loading the agent's form…" />
        : agent.isError ? <Alert tone="error" title="The agent could not be loaded">{describe(agent.error)}</Alert>
        : <InputForm key={agentId} projectId={projectId} handoff={h} agentId={agentId} agentName={agent.data.name ?? agentId}
                     schema={agent.data.inputSchema as Record<string, unknown> | undefined} onCancel={onCancel} />}
    </div>
  );
}

function InputForm({ projectId, handoff: h, agentId, agentName, schema, onCancel }: {
  projectId: string; handoff: Handoff; agentId: string; agentName: string;
  schema: Record<string, unknown> | undefined; onCancel: () => void;
}) {
  const router = useRouter();
  const fields = useMemo(() => fieldsOf(schema), [schema]);
  const [values, setValues] = useState<FormValues>(() => valuesFromInput(fields, h.proposedInput));
  const [errors, setErrors] = useState<FieldErrors>({});
  const [key] = useState(() => crypto.randomUUID());
  const docs = useDocuments(projectId);
  const dataFiles = useReadyDataFiles(projectId, fields.some((f) => f.kind === "dataFile"));
  const sources = useCitableSources(projectId, fields.some((f) => f.kind === "sources"));
  const create = useCreateConversation(projectId);
  const accept = useAcceptHandoff(projectId);
  const [conversationId, setConversationId] = useState<string | null>(null);
  const error = create.error ?? accept.error;

  const start = (input: Record<string, unknown>, convId: string) =>
    accept.mutate({ handoffId: h.handoffId!, idempotencyKey: key, conversationId: convId,
                    agentId: h.suggestedAgentId ? undefined : agentId, input },
      { onSuccess: () => router.push(workspaceHref(projectId, agentId, convId)) });

  return (
    <form className="space-y-3" aria-label="Follow-up input" onSubmit={(e) => {
      e.preventDefault();
      const built = buildInput(fields, values);
      setErrors(built.errors);
      if (Object.keys(built.errors).length > 0) return;
      // One conversation per attempt: a retry after a failed accept reuses it (and the same Idempotency-Key).
      if (conversationId) return start(built.input, conversationId);
      create.mutate({ agentId, title: `Follow-up: ${capability(h.neededCapability)}` }, {
        onSuccess: (c) => { setConversationId(c.id!); start(built.input, c.id!); },
      });
    }}>
      <p className="text-xs text-slate-600">The agent proposed this input. Check it before starting {agentName}.</p>
      <SchemaForm fields={fields} values={values} onChange={setValues} errors={errors} dataFiles={dataFiles} sources={sources}
                  documents={(docs.data ?? []).filter((d) => USABLE.has(d.status ?? ""))
                    .map((d) => ({ documentId: d.documentId!, filename: d.filename ?? "", status: d.status ?? "" }))} />
      {error && <Alert tone="error" title="The follow-up was not started">{why(error)}</Alert>}
      <div className="flex gap-2">
        <Button type="submit" busy={create.isPending || accept.isPending}>Start {agentName}</Button>
        <Button type="button" variant="ghost" onClick={onCancel}>Cancel</Button>
      </div>
    </form>
  );
}

/** "paper.search" -> "Paper search". */
const capability = (c: string | undefined) => humanize((c ?? "").replace(/\./g, " "));
