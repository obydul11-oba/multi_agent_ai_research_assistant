"use client";

import { useParams, usePathname, useRouter, useSearchParams } from "next/navigation";
import { useState } from "react";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { TextArea } from "@/components/ui/Field";
import { Loading, PageHeader } from "@/components/ui/Status";
import { ApiError, describe } from "@/lib/api-client/client";
import type { Prerequisite, Recommendation, Recommendations } from "@/lib/api-client/types";
import { useAgentName } from "@/features/agents/api";
import { isBlocking, prerequisiteText } from "@/features/agents/labels";
import { useStartConversation } from "@/features/agents/useStartConversation";
import { canEdit, useProject } from "@/features/projects/api";
import { BAND_TEXT, useDismiss, useRecommend, useRecommendation } from "./api";

const MIN = 10;
const MAX = 4000;

/**
 * Ch.21.2 #5 Recommendation: describe the task, get ranked agents, select one. Selecting opens a conversation with the
 * agent; the run starts only from its composer (Ch.21.1: every step that spends money is a deliberate click).
 */
export function AskPage() {
  const { id: projectId } = useParams<{ id: string }>();
  const params = useSearchParams();
  const router = useRouter();
  const pathname = usePathname();
  const requestId = params.get("request") ?? undefined;
  const project = useProject(projectId);
  const editable = canEdit(project.data);
  const [text, setText] = useState(params.get("q") ?? "");
  const [error, setError] = useState<string | null>(null);
  const recommend = useRecommend(projectId);
  const stored = useRecommendation(projectId, requestId);

  const submit = (e: React.FormEvent) => {
    e.preventDefault();
    const t = text.trim();
    if (t.length < MIN) return setError(`Describe the task in at least ${MIN} characters.`);
    setError(null);
    recommend.mutate(t, {
      onSuccess: (r) => router.replace(`${pathname}?request=${r.requestId}`, { scroll: false }),
    });
  };

  const outOfScope = recommend.error instanceof ApiError && recommend.error.code === "OUT_OF_SCOPE";
  return (
    <div className="max-w-4xl">
      <PageHeader title="Ask" description="Describe what you want to find out. You will get the agents that fit, best first." />
      {editable ? (
        <form onSubmit={submit} className="space-y-3" noValidate>
          <TextArea label="Your research request" rows={4} maxLength={MAX} value={text} error={error ?? undefined}
                    hint={`${MIN} to ${MAX} characters. Nothing runs until you choose an agent and start it.`}
                    onChange={(e) => setText(e.target.value)} />
          <Button type="submit" busy={recommend.isPending}>Find agents</Button>
        </form>
      ) : <Alert tone="info" title="Read-only">Viewers can see past requests but cannot ask for new ones.</Alert>}

      <div className="mt-8">
        {recommend.isError && (outOfScope
          ? <Alert tone="warning" title="This is outside what the agents can do">{recommend.error.message}</Alert>
          : <Alert tone="error" title="Agents could not be ranked">{describe(recommend.error)}</Alert>)}
        {requestId && !recommend.isPending && (stored.isPending ? <Loading label="Loading suggestions…" />
          : stored.isError ? <Alert tone="error" title="The request could not be loaded">{describe(stored.error)}</Alert>
          : <RecommendationList projectId={projectId} result={stored.data} editable={editable} />)}
      </div>
    </div>
  );
}

/** Ch.21.4 RecommendationList > RecommendationCard. */
function RecommendationList({ projectId, result, editable }: {
  projectId: string; result: Recommendations; editable: boolean;
}) {
  const items = [...(result.recommendations ?? [])].sort((a, b) => (a.rank ?? 0) - (b.rank ?? 0));
  const start = useStartConversation(projectId);
  const agentName = useAgentName();
  return (
    <section aria-label="Suggested agents" className="space-y-4">
      {result.requestText && <p className="text-sm text-slate-700"><span className="font-medium">Request:</span> {result.requestText}</p>}
      {result.analyzerMode === "RULES_FALLBACK" && (
        <Alert tone="warning" title="Simplified matching">
          The request analyser was unavailable, so agents were matched by keywords only. The order may be less precise.
        </Alert>
      )}
      {result.intentSummary && <p className="text-sm text-slate-700"><span className="font-medium">Understood as:</span> {result.intentSummary}</p>}
      {(result.ambiguities ?? []).length > 0 && (
        <Alert tone="info" title="You may want to be more specific about">
          <ul className="list-disc pl-5">{result.ambiguities!.map((a) => <li key={a}>{a}</li>)}</ul>
        </Alert>
      )}
      {start.error && <Alert tone="error" title="The conversation could not be started">{describe(start.error)}</Alert>}
      {items.length === 0 ? <p className="text-sm text-slate-700">No agent fits this request.</p> : (
        <ol className="space-y-3">
          {items.map((r) => (
            <RecommendationCard key={r.recommendationId} projectId={projectId} requestId={result.requestId!} item={r}
                                name={agentName(r.agentId)} editable={editable}
                                busy={start.isPending && start.variables?.agentId === r.agentId}
                                onSelect={() => start.start(r.agentId!, agentName(r.agentId), result.requestText ?? "", {
                                  request: result.requestId!, rec: r.recommendationId!,
                                })} />
          ))}
        </ol>
      )}
    </section>
  );
}

function RecommendationCard({ projectId, requestId, item, name, editable, busy, onSelect }: {
  projectId: string; requestId: string; item: Recommendation; name: string; editable: boolean; busy: boolean;
  onSelect: () => void;
}) {
  const dismiss = useDismiss(projectId, requestId);
  const band = BAND_TEXT[item.matchBand ?? ""] ?? { label: item.matchBand ?? "", icon: "" };
  const missing = (item.missingPrerequisites ?? []) as Prerequisite[];
  const blocked = missing.some(isBlocking);
  const decided = item.userDecision && item.userDecision !== "PENDING" ? item.userDecision : null;
  return (
    <li className={`rounded-lg border bg-white p-4 ${decided === "DISMISSED" ? "border-slate-200 opacity-70" : "border-slate-300"}`}>
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h2 className="font-semibold text-slate-900"><span className="text-slate-500">#{item.rank}</span> {name}</h2>
        <span className="text-sm text-slate-700"><span aria-hidden className="mr-1 tracking-tighter">{band.icon}</span>{band.label}</span>
      </div>
      {item.reason && <p className="mt-2 text-sm text-slate-800">{item.reason}</p>}
      {missing.length > 0 && (
        <div className="mt-2 text-sm">
          <p className="font-medium text-amber-900">{blocked ? "Missing before it can run:" : "Would work better with:"}</p>
          <ul className="list-disc pl-5 text-amber-900">{missing.map((m, i) => <li key={i}>{prerequisiteText(m)}</li>)}</ul>
        </div>
      )}
      <div className="mt-3 flex flex-wrap items-center gap-2">
        {decided === "DISMISSED" ? <span className="text-sm text-slate-600">Dismissed</span>
          : decided === "SELECTED" ? <span className="text-sm text-slate-600">Selected earlier</span> : null}
        {editable && decided !== "DISMISSED" && (
          <Button busy={busy} onClick={onSelect}>Select<span className="sr-only"> {name}</span></Button>
        )}
        {editable && !decided && (
          <Button variant="ghost" busy={dismiss.isPending} onClick={() => dismiss.mutate(item.recommendationId!)}>
            Not this one<span className="sr-only">: {name}</span>
          </Button>
        )}
        {dismiss.isError && <span role="alert" className="text-sm text-red-700">{describe(dismiss.error)}</span>}
      </div>
    </li>
  );
}
