"use client";

import Link from "next/link";
import { useState } from "react";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { SelectField, TextArea } from "@/components/ui/Field";
import { EmptyState, Loading } from "@/components/ui/Status";
import { ApiError, describe } from "@/lib/api-client/client";
import type { Finding, FindingDetail } from "@/lib/api-client/types";
import { CLAIM_TYPES, ClaimTypeBadge, claimStyle, VerificationBadge, verdictText } from "@/lib/trust/claims";
import type { EvidenceTarget } from "@/features/evidence/EvidenceDrawer";
import { useApprove, useBulkApprove, useFinding, useFindings, useReject, useRevise } from "./api";

const STATUS_TEXT: Record<string, string> = {
  PROPOSED: "Awaiting review", APPROVED: "Approved", REJECTED: "Rejected", SUPERSEDED: "Replaced by an edit",
};

const ERRORS: Record<string, string> = {
  VERSION_CONFLICT: "Someone else reviewed or edited this finding since you opened it. The list has been refreshed.",
  ACK_REQUIRED: "Approving an unverified finding needs the acknowledgement and a note.",
  NOT_REVIEWABLE: "This finding can no longer be changed in that way.",
  BULK_NOT_ALLOWED: "Only supported findings whose evidence was all judged supporting can be approved together.",
};

const why = (e: unknown) => (e instanceof ApiError && ERRORS[e.code] ? ERRORS[e.code] : describe(e));

/**
 * Ch.21.4 FindingQueue > FindingCard (Ch.15.6): proposed findings are reviewed before they become project knowledge.
 * Filters live in the URL. Stale findings (a cited document changed) are flagged for re-review.
 */
export function FindingsPanel({ projectId, editable, params, setParam, onOpenEvidence }: {
  projectId: string;
  editable: boolean;
  params: URLSearchParams;
  setParam: (key: string, value: string | undefined) => void;
  onOpenEvidence: (t: EvidenceTarget) => void;
}) {
  const reviewStatus = params.get("status") ?? "PROPOSED";
  const type = params.get("type") ?? undefined;
  const stale = params.get("stale") ?? undefined;
  const open = params.get("finding") ?? undefined;
  const list = useFindings(projectId, { reviewStatus: reviewStatus === "ALL" ? undefined : reviewStatus, type, stale });
  const bulk = useBulkApprove(projectId);
  const [selected, setSelected] = useState<Record<string, number>>({});
  const items = list.data?.pages.flatMap((p) => p.items ?? []) ?? [];
  const bulkable = (f: Finding) => editable && f.reviewStatus === "PROPOSED" && f.findingType === "SUPPORTED";
  const chosen = Object.entries(selected).map(([findingId, version]) => ({ findingId, version }));

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end gap-4">
        <div className="w-48">
          <SelectField label="Review status" value={reviewStatus} onChange={(e) => setParam("status", e.target.value)}>
            <option value="PROPOSED">Awaiting review</option>
            <option value="APPROVED">Approved</option>
            <option value="REJECTED">Rejected</option>
            <option value="SUPERSEDED">Replaced by an edit</option>
            <option value="ALL">All</option>
          </SelectField>
        </div>
        <div className="w-48">
          <SelectField label="Type" value={type ?? ""} onChange={(e) => setParam("type", e.target.value || undefined)}>
            <option value="">All types</option>
            {CLAIM_TYPES.map((t) => <option key={t} value={t}>{claimStyle(t).label}</option>)}
          </SelectField>
        </div>
        <div className="w-48">
          <SelectField label="Freshness" value={stale ?? ""} onChange={(e) => setParam("stale", e.target.value || undefined)}>
            <option value="">All</option>
            <option value="true">Stale only</option>
            <option value="false">Current only</option>
          </SelectField>
        </div>
        {editable && chosen.length > 0 && (
          <Button busy={bulk.isPending} onClick={() => bulk.mutate({ items: chosen }, { onSuccess: () => setSelected({}) })}>
            Approve {chosen.length} selected
          </Button>
        )}
      </div>
      {bulk.isError && <Alert tone="error" title="Nothing was approved">{why(bulk.error)}</Alert>}
      {list.isPending ? <Loading label="Loading findings…" />
        : list.isError ? <Alert tone="error" title="Findings could not be loaded">{describe(list.error)}</Alert>
        : items.length === 0 ? (
          <EmptyState title={reviewStatus === "PROPOSED" ? "Nothing to review" : "No findings match"}>
            Findings appear here when an agent run completes.
          </EmptyState>
        ) : (
          <ul className="space-y-3" aria-label="Findings">
            {items.map((f) => (
              <FindingCard key={f.findingId} projectId={projectId} finding={f} editable={editable}
                           expanded={open === f.findingId}
                           onToggle={() => setParam("finding", open === f.findingId ? undefined : f.findingId)}
                           selectable={bulkable(f)} selected={f.findingId! in selected}
                           onSelect={(on) => setSelected((s) => {
                             const next = { ...s };
                             if (on) next[f.findingId!] = f.version ?? 0; else delete next[f.findingId!];
                             return next;
                           })}
                           onOpenEvidence={onOpenEvidence} />
            ))}
          </ul>
        )}
      {list.hasNextPage && (
        <Button variant="secondary" busy={list.isFetchingNextPage} onClick={() => void list.fetchNextPage()}>Load more</Button>
      )}
    </div>
  );
}

function FindingCard({ projectId, finding: f, editable, expanded, onToggle, selectable, selected, onSelect,
                       onOpenEvidence }: {
  projectId: string; finding: Finding; editable: boolean; expanded: boolean; onToggle: () => void;
  selectable: boolean; selected: boolean; onSelect: (on: boolean) => void; onOpenEvidence: (t: EvidenceTarget) => void;
}) {
  return (
    <li className={`rounded-md border bg-white p-3 text-sm ${f.findingType === "UNVERIFIED" ? "border-amber-400" : "border-slate-200"}`}>
      <div className="flex items-start gap-3">
        {selectable && (
          <input type="checkbox" checked={selected} onChange={(e) => onSelect(e.target.checked)}
                 aria-label={`Select for approval: ${f.statement}`} className="mt-1 size-4 accent-indigo-700" />
        )}
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-2">
            <ClaimTypeBadge type={f.findingType} />
            <span className="text-xs text-slate-600">{STATUS_TEXT[f.reviewStatus ?? ""] ?? f.reviewStatus}</span>
            {f.stale && <span className="rounded bg-amber-100 px-2 py-0.5 text-xs font-medium text-amber-950">
              <span aria-hidden>↻ </span>Stale: a cited document changed</span>}
            {f.contradiction && <span className="rounded bg-red-100 px-2 py-0.5 text-xs font-medium text-red-900">
              <span aria-hidden>⇄ </span>Contradicting evidence</span>}
          </div>
          <p className="mt-1 text-slate-900">{f.statement}</p>
          {f.reviewNote && <p className="mt-1 text-xs text-slate-600">Review note: {f.reviewNote}</p>}
          <div className="mt-2 flex flex-wrap gap-3">
            <Button variant="ghost" className="px-2 py-1 text-xs" aria-expanded={expanded} onClick={onToggle}>
              {expanded ? "Hide evidence" : editable ? "Evidence and review" : "Evidence"}
            </Button>
            {f.executionId && <Link className="self-center text-xs text-indigo-800 underline"
                                    href={`/projects/${projectId}/executions/${f.executionId}`}>From this run</Link>}
          </div>
          {expanded && <FindingDetailView projectId={projectId} findingId={f.findingId!} editable={editable}
                                           onOpenEvidence={onOpenEvidence} />}
        </div>
      </div>
    </li>
  );
}

function FindingDetailView({ projectId, findingId, editable, onOpenEvidence }: {
  projectId: string; findingId: string; editable: boolean; onOpenEvidence: (t: EvidenceTarget) => void;
}) {
  const detail = useFinding(projectId, findingId);
  if (detail.isPending) return <Loading label="Loading evidence…" />;
  if (detail.isError) return <p className="text-red-700">{describe(detail.error)}</p>;
  const d = detail.data;
  return (
    <div className="mt-3 space-y-3 border-t border-slate-200 pt-3">
      {d.downgradeReason && (
        <p className="text-xs text-amber-900">
          Proposed as {claimStyle(d.proposedType).label.toLowerCase()}; changed by the checks: {d.downgradeReason}
        </p>
      )}
      {(d.evidence ?? []).length === 0 ? <p className="text-slate-600">No evidence is attached.</p> : (
        <ul className="space-y-2" aria-label="Evidence">
          {d.evidence!.map((ev) => (
            <li key={ev.evidenceId} className="rounded border border-slate-200 bg-slate-50 p-2">
              <div className="flex flex-wrap items-center gap-2 text-xs">
                <span className="font-medium">{ev.title ?? "Document"}</span>
                {ev.page && <span>p. {ev.page}</span>}
                {ev.verificationStatus && <VerificationBadge status={ev.verificationStatus} />}
                {ev.current === false && <span className="text-amber-900">earlier version</span>}
              </div>
              {ev.quote && <p className="mt-1">“{ev.quote}”</p>}
              {verdictText(ev.supportVerdict) && <p className="mt-1 text-xs text-slate-700">{verdictText(ev.supportVerdict)}</p>}
              {ev.chunkId && (
                <Button variant="secondary" className="mt-1 px-2 py-1 text-xs"
                        onClick={() => onOpenEvidence({ chunkId: ev.chunkId!, evidence: ev, claim: d.statement })}>
                  Open passage
                </Button>
              )}
            </li>
          ))}
        </ul>
      )}
      {editable && <ReviewActions projectId={projectId} finding={d} />}
    </div>
  );
}

function ReviewActions({ projectId, finding: f }: { projectId: string; finding: FindingDetail }) {
  const approve = useApprove(projectId);
  const reject = useReject(projectId);
  const revise = useRevise(projectId);
  const [note, setNote] = useState("");
  const [ack, setAck] = useState(false);
  const [editing, setEditing] = useState(false);
  const [statement, setStatement] = useState(f.statement ?? "");
  const [done, setDone] = useState<string | null>(null);
  const unverified = f.findingType === "UNVERIFIED";
  const canApprove = f.reviewStatus === "PROPOSED" || f.reviewStatus === "REJECTED";
  const canReject = f.reviewStatus === "PROPOSED" || f.reviewStatus === "APPROVED";
  const error = approve.error ?? reject.error ?? revise.error;
  const base = { findingId: f.findingId!, version: f.version ?? 0, note: note.trim() || undefined };
  if (!canApprove && !canReject) return null;
  return (
    <div className="space-y-2">
      <TextArea label={unverified ? "Note (required to approve an unverified finding)" : "Review note (optional)"}
                rows={2} maxLength={2000} value={note} onChange={(e) => setNote(e.target.value)} />
      {unverified && canApprove && (
        <label className="flex items-start gap-2 text-sm">
          <input type="checkbox" checked={ack} onChange={(e) => setAck(e.target.checked)} className="mt-0.5 size-4 accent-indigo-700" />
          I understand this finding is not backed by located evidence and stays labelled unverified.
        </label>
      )}
      {editing && (
        <TextArea label="Edited statement" rows={3} maxLength={4000} value={statement}
                  hint="Saving creates a new finding with the same evidence; this one is kept as replaced."
                  onChange={(e) => setStatement(e.target.value)} />
      )}
      <div className="flex flex-wrap gap-2">
        {canApprove && !editing && (
          <Button busy={approve.isPending} disabled={unverified && (!ack || !note.trim())}
                  onClick={() => approve.mutate({ ...base, acknowledgeUnverified: unverified ? ack : undefined },
                    { onSuccess: () => setDone("Approved") })}>
            Approve
          </Button>
        )}
        {canReject && !editing && (
          <Button variant="secondary" busy={reject.isPending}
                  onClick={() => reject.mutate(base, { onSuccess: () => setDone("Rejected") })}>
            {f.reviewStatus === "APPROVED" ? "Withdraw approval" : "Reject"}
          </Button>
        )}
        {canReject && (editing ? (
          <>
            <Button busy={revise.isPending} disabled={statement.trim().length < 5}
                    onClick={() => revise.mutate({ ...base, statement: statement.trim() },
                      { onSuccess: () => { setEditing(false); setDone("Saved as a new finding"); } })}>
              Save edit
            </Button>
            <Button variant="ghost" onClick={() => setEditing(false)}>Cancel edit</Button>
          </>
        ) : <Button variant="ghost" onClick={() => setEditing(true)}>Edit statement</Button>)}
      </div>
      {error && <Alert tone="error" title="The review was not saved">{why(error)}</Alert>}
      {done && !error && <p role="status" className="text-sm text-emerald-800">{done}.</p>}
    </div>
  );
}
