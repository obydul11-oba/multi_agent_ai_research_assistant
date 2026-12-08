"use client";

import { useReadyDataFiles } from "@/features/data/api";
import { useCitableSources } from "@/features/knowledge/api";
import { useMemo, useRef, useState } from "react";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { ApiError, describe } from "@/lib/api-client/client";
import type { AgentDetail } from "@/lib/api-client/types";
import { buildInput, documentIds, fieldsOf, initialValues, mainField, type FieldErrors, type FormValues }
  from "@/lib/schema-form/model";
import { SchemaForm, type PickableDocument } from "@/lib/schema-form/SchemaForm";
import { usePostMessage } from "@/features/conversations/api";
import { useStartExecution } from "@/features/executions/api";

const START_ERRORS: Record<string, string> = {
  PREREQUISITE_MISSING: "The project is missing something this agent needs.",
  CONCURRENCY_LIMIT: "Too many runs are going. Wait for one to finish.",
  COST_CAP: "Today's spending limit is reached. Try again tomorrow.",
  AGENT_UNAVAILABLE: "This agent is not available right now.",
  INPUT_INVALID: "Some input does not match what the agent accepts.",
};

/**
 * Ch.21.4 AgentComposer > SchemaForm, DocumentPicker, StartButton. The agent's input schema becomes a short form whose
 * main field is free text (Ch.21.3). Submitting posts the person's words to the conversation, then starts the run.
 */
export function Composer({ projectId, conversationId, agent, documents, busyRun, prefill, recommendationId,
                           onStarted }: {
  projectId: string;
  conversationId: string;
  agent: AgentDetail;
  documents: PickableDocument[];
  busyRun: boolean;
  prefill?: string;
  recommendationId?: string;
  onStarted: (executionId: string) => void;
}) {
  const fields = useMemo(() => fieldsOf(agent.inputSchema as Record<string, unknown> | undefined), [agent.inputSchema]);
  const main = mainField(fields);
  const [values, setValues] = useState<FormValues>(() => {
    const v = initialValues(fields);
    return main && prefill ? { ...v, [main.name]: prefill } : v;
  });
  const [errors, setErrors] = useState<FieldErrors>({});
  const [failure, setFailure] = useState<string | null>(null);
  const post = usePostMessage(conversationId);
  const start = useStartExecution(projectId);
  const dataFiles = useReadyDataFiles(projectId, fields.some((f) => f.kind === "dataFile"));
  const sources = useCitableSources(projectId, fields.some((f) => f.kind === "sources"));
  // One key per submitted form: retrying after a network failure cannot start a second run (Ch.20.7).
  const attempt = useRef<{ key: string; posted: boolean } | null>(null);

  const required = fields.filter((f) => f !== main && f.required);
  const optional = fields.filter((f) => f !== main && !f.required);
  const busy = post.isPending || start.isPending;

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setFailure(null);
    const built = buildInput(fields, values);
    setErrors(built.errors);
    if (Object.keys(built.errors).length > 0) return;
    attempt.current ??= { key: crypto.randomUUID(), posted: false };
    const ids = documentIds(fields, values);
    const text = main && typeof values[main.name] === "string" ? (values[main.name] as string).trim() : "";
    try {
      if (!attempt.current.posted) {
        await post.mutateAsync({
          content: text || `Run ${agent.name ?? agent.agentId}`,
          attachments: ids.map((documentId) => ({ documentId })),
        });
        attempt.current.posted = true;
      }
      const run = await start.mutateAsync({
        idempotencyKey: attempt.current.key,
        body: { agentId: agent.agentId!, conversationId, recommendationId, input: built.input },
      });
      attempt.current = null;
      setValues(initialValues(fields));
      if (run.executionId) onStarted(run.executionId);
    } catch (err) {
      if (err instanceof ApiError && err.status !== 0) attempt.current = attempt.current?.posted
        ? { key: crypto.randomUUID(), posted: true } : null;   // the server answered: a new click is a new request
      setFailure(err instanceof ApiError && START_ERRORS[err.code] ? `${START_ERRORS[err.code]} ${err.message}` : describe(err));
    }
  };

  const form = (list: typeof fields) => (
    <SchemaForm fields={list} values={values} onChange={setValues} errors={errors} documents={documents}
                dataFiles={dataFiles} sources={sources}
                disabled={busy} />
  );
  return (
    <form onSubmit={submit} noValidate aria-label={`Start ${agent.name ?? "the agent"}`}
          className="space-y-4 rounded-lg border border-slate-300 bg-white p-4">
      {main && form([main])}
      {required.length > 0 && form(required)}
      {optional.length > 0 && (
        <details className="rounded-md border border-slate-200 px-3 py-2">
          <summary className="cursor-pointer text-sm font-medium text-slate-800">More options</summary>
          <div className="mt-3">{form(optional)}</div>
        </details>
      )}
      {failure && <Alert tone="error" title="The run did not start">{failure}</Alert>}
      {Object.keys(errors).length > 0 && (
        <p role="alert" className="text-sm text-red-700">Some fields need attention.</p>
      )}
      <div className="flex items-center gap-3">
        <Button type="submit" busy={busy} disabled={busyRun}>Start run</Button>
        <span className="text-xs text-slate-600">
          {busyRun ? "A run is going in this conversation. You can start another when it ends."
            : "Starting a run uses model credits."}
        </span>
      </div>
    </form>
  );
}
