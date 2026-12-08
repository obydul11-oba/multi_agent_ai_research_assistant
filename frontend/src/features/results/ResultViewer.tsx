"use client";

import Link from "next/link";
import { useParams } from "next/navigation";
import { useMemo, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { Loading, PageHeader } from "@/components/ui/Status";
import { api, ApiError, call, describe } from "@/lib/api-client/client";
import type { Finding, Passage } from "@/lib/api-client/types";
import { keys } from "@/lib/query";
import { CLAIM_TYPES, ClaimTypeBadge } from "@/lib/trust/claims";
import { doiUrl, ExternalLink } from "@/lib/trust/ExternalLink";
import { SafeMarkdown } from "@/lib/trust/SafeMarkdown";
import { useAgentName } from "@/features/agents/api";
import { useDocuments } from "@/features/documents/api";
import { EvidenceDrawer, type EvidenceTarget } from "@/features/evidence/EvidenceDrawer";
import { useExecution } from "@/features/executions/api";
import { statusLabel } from "@/features/executions/status";
import { useFindings } from "@/features/knowledge/api";
import { DatasetsView, StatisticsView } from "./DataViews";
import { ReviewView, WritingView } from "./WritingViews";
import { MethodologyView, QuestionsAndHypotheses } from "./DesignViews";
import { exportMarkdown } from "./exportMarkdown";
import {
  candidates, disagreements, gaps, KNOWN_SCHEMAS, matrix, paperSummaries, readPayload, searchLog, strings,
  type Claim, type EvidenceRef,
} from "./payload";

type Open = (t: EvidenceTarget) => void;

/**
 * Ch.21.2 #11 Result viewer: summary, claims by type, the agent's own sections (matrix, gaps, candidates), the
 * evidence drawer and export. A result whose format has no dedicated view is shown from its stored Markdown.
 */
export function ResultViewer() {
  const { id: projectId, executionId } = useParams<{ id: string; executionId: string }>();
  const run = useExecution(executionId);
  const agentName = useAgentName();
  const findings = useFindings(projectId, { executionId });
  const docs = useDocuments(projectId);
  const [target, setTarget] = useState<EvidenceTarget | null>(null);
  const payload = useMemo(() => readPayload(run.data?.output?.payload), [run.data?.output?.payload]);

  if (run.isPending) return <Loading label="Loading the result…" />;
  if (run.isError) {
    const missing = run.error instanceof ApiError && run.error.status === 404;
    return <Alert tone="error" title={missing ? "Run not found" : "The result could not be loaded"}>
      {missing ? "It does not exist, or you do not have access to it." : describe(run.error)}
    </Alert>;
  }
  const e = run.data;
  const runsHref = `/projects/${projectId}/executions?run=${executionId}`;
  if (e.status !== "COMPLETED" || !e.output) {
    return (
      <div className="max-w-3xl">
        <PageHeader title={`${agentName(e.agentId)} result`} />
        <Alert tone="info" title={`This run is ${statusLabel(e.status).toLowerCase()}`}>
          There is no result to show. <Link className="underline" href={runsHref}>Follow the run</Link>
        </Alert>
      </div>
    );
  }
  const schemaId = e.output.schemaId ?? "";
  const known = KNOWN_SCHEMAS.has(schemaId);
  const allFindings = findings.data?.pages.flatMap((p) => p.items ?? []) ?? [];
  const byStatement = new Map(allFindings.map((f) => [f.statement, f]));
  const names = new Map((docs.data ?? []).map((d) => [d.documentId!, d.filename ?? "document"]));
  const docName = (id: string) => names.get(id) ?? "A document no longer in the project";

  return (
    <div className="max-w-5xl">
      <PageHeader title={`${agentName(e.agentId)} result`}
                  description={<>Finished {e.finishedAt ? new Date(e.finishedAt).toLocaleString() : ""} ·{" "}
                    <Link className="underline" href={runsHref}>Run details</Link></>}
                  actions={<ExportButton projectId={projectId} executionId={executionId} title={`${agentName(e.agentId)} result`}
                                         payload={payload} schemaId={e.output.schemaId ?? ""} />} />
      {!known && (
        <div className="mb-6">
          <Alert tone="info" title="Shown as text">
            This result&apos;s format ({schemaId || "unknown"}) has no dedicated view here, so its stored text is shown.
          </Alert>
        </div>
      )}
      {known ? (
        <div className="space-y-8">
          {payload.summary && (
            <section aria-labelledby="summary-h">
              <h2 id="summary-h" className="mb-2 text-lg font-semibold">Summary</h2>
              <p className="text-xs text-slate-600">Written by the agent.</p>
              <SafeMarkdown text={payload.summary} />
            </section>
          )}
          <ClaimList projectId={projectId} claims={payload.claims} findings={byStatement} onOpen={setTarget} />
          {schemaId === "literature-review/1" && <LiteratureReview raw={payload.raw} docName={docName} onOpen={setTarget} />}
          {schemaId === "research-gap/1" && <GapList raw={payload.raw} onOpen={setTarget} />}
          {schemaId === "research-discovery/1" && <Candidates projectId={projectId} raw={payload.raw} />}
          {schemaId === "question-hypothesis/1" && <QuestionsAndHypotheses raw={payload.raw} />}
          {schemaId === "methodology/1" && <MethodologyView raw={payload.raw} />}
          {schemaId === "dataset-discovery/1" && <DatasetsView raw={payload.raw} />}
          {schemaId === "statistical-analysis/1" && <StatisticsView raw={payload.raw} />}
          {schemaId === "academic-writing/1" && <WritingView raw={payload.raw} />}
          {schemaId === "critical-reviewer/1" && <ReviewView raw={payload.raw} />}
          {payload.limitations.length > 0 && (
            <section aria-labelledby="lim-h">
              <h2 id="lim-h" className="mb-2 text-lg font-semibold">Limitations</h2>
              <ul className="list-disc space-y-1 pl-5 text-sm">{payload.limitations.map((l) => <li key={l}>{l}</li>)}</ul>
            </section>
          )}
          {payload.handoffs.length > 0 && (
            <section aria-labelledby="handoff-h">
              <h2 id="handoff-h" className="mb-2 text-lg font-semibold">Suggested follow-ups</h2>
              <ul className="list-disc space-y-1 pl-5 text-sm">
                {payload.handoffs.map((h, i) => (
                  <li key={i}>{h.needed_capability}{h.reason ? <> — <span className="text-slate-600">agent-generated reason:</span> {h.reason}</> : null}</li>
                ))}
              </ul>
              <p className="mt-1 text-sm"><Link className="text-indigo-800 underline" href={`/projects/${projectId}/knowledge?tab=handoffs&handoffs=ALL&from=${executionId}`}>
                Decide in Knowledge → Follow-ups</Link></p>
            </section>
          )}
        </div>
      ) : <SafeMarkdown text={e.output.renderedMarkdown ?? JSON.stringify(e.output.payload, null, 2)} />}
      <EvidenceDrawer projectId={projectId} target={target} onClose={() => setTarget(null)} />
    </div>
  );
}

const REVIEW_TEXT: Record<string, string> = {
  PROPOSED: "Awaiting review", APPROVED: "Approved", REJECTED: "Rejected", SUPERSEDED: "Edited since",
};

/** Ch.21.4 ClaimList: grouped by type; SUPPORTED claims open their passage in one click (Ch.21.8). */
function ClaimList({ projectId, claims, findings, onOpen }: {
  projectId: string; claims: Claim[]; findings: Map<string | undefined, Finding>; onOpen: Open;
}) {
  if (claims.length === 0) return null;
  return (
    <section aria-labelledby="claims-h">
      <h2 id="claims-h" className="mb-2 text-lg font-semibold">Claims</h2>
      <div className="space-y-5">
        {CLAIM_TYPES.map((type) => {
          const group = claims.filter((c) => c.finding_type === type);
          if (group.length === 0) return null;
          return (
            <div key={type}>
              <h3 className="mb-2 flex items-center gap-2 text-sm font-semibold"><ClaimTypeBadge type={type} />
                <span className="text-slate-600">{group.length}</span></h3>
              <ul className="space-y-2">
                {group.map((c, i) => {
                  const f = findings.get(c.statement);
                  return (
                    <li key={i} className={`rounded-md border p-3 text-sm ${type === "UNVERIFIED"
                      ? "border-amber-400 bg-amber-50" : "border-slate-200 bg-white"}`}>
                      <p className="text-slate-900">{type === "UNVERIFIED" && <span className="font-semibold">Unverified: </span>}{c.statement}</p>
                      <div className="mt-2 flex flex-wrap items-center gap-2">
                        <EvidenceButtons refs={c.evidence} claim={c.statement} findingId={f?.findingId} onOpen={onOpen} />
                        {f && (
                          <Link className="text-xs text-indigo-800 underline"
                                href={`/projects/${projectId}/knowledge?tab=findings&status=${f.reviewStatus}&finding=${f.findingId}`}>
                            {REVIEW_TEXT[f.reviewStatus ?? ""] ?? f.reviewStatus}{f.stale ? " · stale" : ""}
                          </Link>
                        )}
                      </div>
                    </li>
                  );
                })}
              </ul>
            </div>
          );
        })}
      </div>
    </section>
  );
}

function EvidenceButtons({ refs, claim, findingId, onOpen, label = "Passage" }: {
  refs: EvidenceRef[]; claim?: string; findingId?: string; onOpen: Open; label?: string;
}) {
  if (refs.length === 0) return <span className="text-xs text-slate-600">No cited passage</span>;
  return (
    <>
      {refs.map((r, i) => (
        <Button key={`${r.chunk_id}-${i}`} variant="secondary" className="px-2 py-1 text-xs"
                onClick={() => onOpen({ chunkId: r.chunk_id, quote: r.quote, claim, findingId })}>
          {label} {i + 1}<span className="sr-only">{claim ? ` for: ${claim}` : ""}</span>
        </Button>
      ))}
    </>
  );
}

/** Ch.21.4 MatrixTable plus the review's per-paper summaries, common findings and disagreements. */
function LiteratureReview({ raw, docName, onOpen }: { raw: Record<string, unknown>; docName: (id: string) => string; onOpen: Open }) {
  const rows = matrix(raw);
  const dims = [...new Set(rows.flatMap((r) => r.cells.map((c) => c.dimension)))];
  const summaries = paperSummaries(raw);
  const common = strings(raw, "common_findings");
  const disputes = disagreements(raw);
  return (
    <>
      {rows.length > 0 && (
        <section aria-labelledby="matrix-h">
          <h2 id="matrix-h" className="mb-2 text-lg font-semibold">Comparison matrix</h2>
          <div className="overflow-x-auto">
            <table className="min-w-full border-collapse text-sm">
              <caption className="sr-only">Papers compared by dimension</caption>
              <thead><tr>
                <th scope="col" className="border border-slate-300 bg-slate-50 px-2 py-1 text-left">Paper</th>
                {dims.map((d) => <th key={d} scope="col" className="border border-slate-300 bg-slate-50 px-2 py-1 text-left capitalize">{d}</th>)}
              </tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.document_id}>
                    <th scope="row" className="border border-slate-300 px-2 py-1 text-left align-top font-medium">{docName(r.document_id)}</th>
                    {dims.map((d) => {
                      const cell = r.cells.find((c) => c.dimension === d);
                      return (
                        <td key={d} className="border border-slate-300 px-2 py-1 align-top">
                          {cell ? <>
                            <p>{cell.value || "–"}</p>
                            {cell.refs.length > 0 && <div className="mt-1 flex flex-wrap gap-1">
                              <EvidenceButtons refs={cell.refs} claim={`${docName(r.document_id)}: ${d}`} onOpen={onOpen} label="Source" />
                            </div>}
                          </> : "–"}
                        </td>
                      );
                    })}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}
      {summaries.length > 0 && (
        <section aria-labelledby="papers-h">
          <h2 id="papers-h" className="mb-2 text-lg font-semibold">Papers</h2>
          <ul className="space-y-2 text-sm">
            {summaries.map((s) => (
              <li key={s.document_id} className="rounded-md border border-slate-200 bg-white p-3">
                <p className="font-medium">{docName(s.document_id)}</p>
                <p className="mt-1">{s.summary}</p>
                {s.refs.length > 0 && <div className="mt-2 flex flex-wrap gap-1">
                  <EvidenceButtons refs={s.refs} claim={docName(s.document_id)} onOpen={onOpen} label="Source" /></div>}
              </li>
            ))}
          </ul>
        </section>
      )}
      {common.length > 0 && (
        <section aria-labelledby="common-h">
          <h2 id="common-h" className="mb-2 text-lg font-semibold">Common findings</h2>
          <ul className="list-disc space-y-1 pl-5 text-sm">{common.map((c) => <li key={c}>{c}</li>)}</ul>
        </section>
      )}
      {disputes.length > 0 && (
        <section aria-labelledby="dis-h">
          <h2 id="dis-h" className="mb-2 text-lg font-semibold">Disagreements</h2>
          <p className="mb-2 text-xs text-slate-600">Both sides are shown; the agent does not decide between them.</p>
          <ul className="space-y-2 text-sm">
            {disputes.map((d) => (
              <li key={d.topic} className="rounded-md border border-slate-200 bg-white p-3">
                <p className="font-medium">{d.topic}</p>
                <ul className="mt-1 list-disc pl-5">{d.positions.map((p) => <li key={p}>{p}</li>)}</ul>
                {d.refs.length > 0 && <div className="mt-2 flex flex-wrap gap-1">
                  <EvidenceButtons refs={d.refs} claim={d.topic} onOpen={onOpen} label="Source" /></div>}
              </li>
            ))}
          </ul>
        </section>
      )}
    </>
  );
}

const GAP_LABEL: Record<string, { icon: string; text: string }> = {
  EVIDENCE_BACKED: { icon: "✓", text: "Evidence-backed" },
  SPECULATIVE: { icon: "?", text: "Speculative" },
};

/** Ch.21.4 GapList: each gap with its label, coverage statement, and both supporting and counter-evidence. */
function GapList({ raw, onOpen }: { raw: Record<string, unknown>; onOpen: Open }) {
  const list = gaps(raw);
  const examined = typeof raw.sources_examined === "number" ? raw.sources_examined : undefined;
  if (list.length === 0) return null;
  return (
    <section aria-labelledby="gaps-h">
      <h2 id="gaps-h" className="mb-2 text-lg font-semibold">Research gaps</h2>
      <p className="mb-2 text-xs text-slate-600">
        A gap means it was not found in what was examined{examined !== undefined ? ` (${examined} sources)` : ""}; it is
        not a claim that nobody has studied it.
      </p>
      <ul className="space-y-3">
        {list.map((g) => {
          const label = GAP_LABEL[g.label ?? ""] ?? { icon: "?", text: g.label ?? "Unlabelled" };
          return (
            <li key={g.title} className="rounded-md border border-slate-200 bg-white p-3 text-sm">
              <div className="flex flex-wrap items-center gap-2">
                <h3 className="font-semibold">{g.title}</h3>
                <span className="rounded bg-slate-100 px-2 py-0.5 text-xs"><span aria-hidden>{label.icon} </span>{label.text}</span>
                {g.gap_type && <span className="text-xs text-slate-600 capitalize">{g.gap_type.toLowerCase()} gap</span>}
              </div>
              {g.description && <p className="mt-1">{g.description}</p>}
              {g.coverage && <p className="mt-1 text-slate-700"><span className="font-medium">Coverage:</span> {g.coverage}</p>}
              {g.suggested_direction && <p className="mt-1 text-slate-700"><span className="font-medium">Direction:</span> {g.suggested_direction}</p>}
              <div className="mt-2 flex flex-wrap items-center gap-1">
                <span className="text-xs font-medium">Supporting:</span>
                <EvidenceButtons refs={g.supporting} claim={g.title} onOpen={onOpen} />
              </div>
              {g.counter.length > 0 && (
                <div className="mt-1 flex flex-wrap items-center gap-1">
                  <span className="text-xs font-medium text-amber-900">Counter-evidence:</span>
                  <EvidenceButtons refs={g.counter} claim={`Against: ${g.title}`} onOpen={onOpen} label="Counter" />
                </div>
              )}
            </li>
          );
        })}
      </ul>
    </section>
  );
}

/** Discovery candidates and the search log (Ch.24.7: discovery is reported so it can be repeated). */
function Candidates({ projectId, raw }: { projectId: string; raw: Record<string, unknown> }) {
  const list = candidates(raw);
  const log = searchLog(raw);
  const excluded = typeof raw.excluded_count === "number" ? raw.excluded_count : 0;
  return (
    <>
      <section aria-labelledby="cand-h">
        <h2 id="cand-h" className="mb-2 text-lg font-semibold">Candidate papers</h2>
        <p className="mb-2 text-sm text-slate-700">
          {list.length} found{excluded ? `, ${excluded} excluded by your criteria` : ""}. Include or exclude them in{" "}
          <Link className="text-indigo-800 underline" href={`/projects/${projectId}/knowledge?tab=sources`}>Knowledge → Sources</Link>,
          where their DOIs are checked.
        </p>
        <ul className="space-y-2 text-sm">
          {list.map((c) => (
            <li key={`${c.title}-${c.doi ?? ""}`} className="rounded-md border border-slate-200 bg-white p-3">
              <p className="font-medium">{c.title}</p>
              <p className="text-slate-700">{c.authors.slice(0, 5).join(", ")}{c.authors.length > 5 ? ", et al." : ""}
                {c.year ? ` (${c.year})` : ""}{c.venue ? ` · ${c.venue}` : ""}</p>
              <div className="mt-1 flex flex-wrap gap-3">
                {c.doi && <ExternalLink href={doiUrl(c.doi)}>DOI {c.doi}</ExternalLink>}
                {!c.doi && c.url && <ExternalLink href={c.url}>Record</ExternalLink>}
                {c.access_status && <span className="text-xs text-slate-600">Access: {c.access_status.toLowerCase()}</span>}
              </div>
              {c.relevance_reason && <p className="mt-1 text-slate-700"><span className="font-medium">Why (agent-generated):</span> {c.relevance_reason}</p>}
            </li>
          ))}
        </ul>
      </section>
      {log.length > 0 && (
        <section aria-labelledby="log-h">
          <h2 id="log-h" className="mb-2 text-lg font-semibold">Search log</h2>
          <table className="min-w-full border-collapse text-sm">
            <thead><tr>{["Provider", "Query", "Results", "When"].map((h) =>
              <th key={h} scope="col" className="border border-slate-300 bg-slate-50 px-2 py-1 text-left">{h}</th>)}</tr></thead>
            <tbody>{log.map((l, i) => (
              <tr key={i}>
                <td className="border border-slate-300 px-2 py-1">{l.provider}</td>
                <td className="border border-slate-300 px-2 py-1">{l.query}</td>
                <td className="border border-slate-300 px-2 py-1">{l.result_count ?? "–"}</td>
                <td className="border border-slate-300 px-2 py-1">{l.searched_at ? new Date(l.searched_at).toLocaleString() : "–"}</td>
              </tr>
            ))}</tbody>
          </table>
        </section>
      )}
    </>
  );
}

/** Export as Markdown; UNVERIFIED claims are left out unless the person includes them (Ch.21.8). */
function ExportButton({ projectId, executionId, title, payload, schemaId }: {
  projectId: string; executionId: string; title: string; payload: ReturnType<typeof readPayload>; schemaId: string;
}) {
  const qc = useQueryClient();
  const [includeUnverified, setInclude] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const hasUnverified = payload.claims.some((c) => c.finding_type === "UNVERIFIED");
  const run = async () => {
    setBusy(true);
    setError(null);
    try {
      const ids = [...new Set(payload.claims.filter((c) => includeUnverified || c.finding_type !== "UNVERIFIED")
        .flatMap((c) => c.evidence.map((e) => e.chunk_id)))];
      const passages = new Map<string, Passage>();
      await Promise.all(ids.map(async (chunkId) => {
        try {
          passages.set(chunkId, await qc.fetchQuery({
            queryKey: keys.passage(projectId, chunkId),
            queryFn: () => call(api.GET("/api/v1/projects/{projectId}/chunks/{chunkId}", {
              params: { path: { projectId, chunkId } } })),
          }));
        } catch { /* a passage that is gone is cited without its page */ }
      }));
      const md = exportMarkdown(title, payload, passages, includeUnverified, schemaId);
      const url = URL.createObjectURL(new Blob([md], { type: "text/markdown;charset=utf-8" }));
      const a = document.createElement("a");
      a.href = url;
      a.download = `result-${executionId.slice(0, 8)}.md`;
      a.click();
      URL.revokeObjectURL(url);
    } catch (e) {
      setError(describe(e));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="flex flex-col items-end gap-1">
      <Button variant="secondary" busy={busy} onClick={run}>Export as Markdown</Button>
      {hasUnverified && (
        <label className="flex items-center gap-1 text-xs text-slate-700">
          <input type="checkbox" checked={includeUnverified} onChange={(e) => setInclude(e.target.checked)}
                 className="accent-indigo-700" />
          Include unverified claims
        </label>
      )}
      {error && <p role="alert" className="text-xs text-red-700">{error}</p>}
    </div>
  );
}
