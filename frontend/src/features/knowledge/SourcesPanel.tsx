"use client";

import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { SelectField } from "@/components/ui/Field";
import { EmptyState, Loading } from "@/components/ui/Status";
import { ApiError, describe } from "@/lib/api-client/client";
import type { Source } from "@/lib/api-client/types";
import { VerificationBadge } from "@/lib/trust/claims";
import { doiUrl, ExternalLink } from "@/lib/trust/ExternalLink";
import { useDecideMerge, useSetInclusion, useSource, useSources } from "./api";

const INCLUSION_TEXT: Record<string, string> = { CANDIDATE: "Candidate", INCLUDED: "Included", EXCLUDED: "Excluded" };

const MERGE_ERRORS: Record<string, string> = {
  NOT_A_MERGE_PROPOSAL: "This possible duplicate was already decided.",
  DUPLICATE_DOI: "Both records carry the same DOI, so they cannot be kept separate. Confirm the merge instead.",
};

/**
 * Ch.21.4 SourceList / Ch.24.4–24.5: the project's bibliographic records with their verification status, inclusion
 * and possible duplicates. A duplicate is only proposed by the system; the person confirms or dismisses it.
 */
export function SourcesPanel({ projectId, editable, params, setParam }: {
  projectId: string; editable: boolean; params: URLSearchParams; setParam: (k: string, v: string | undefined) => void;
}) {
  const inclusion = params.get("inclusion") ?? undefined;
  const verificationStatus = params.get("verification") ?? undefined;
  const list = useSources(projectId, { inclusion, verificationStatus });
  const items = list.data?.pages.flatMap((p) => p.items ?? []) ?? [];
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap gap-4">
        <div className="w-48">
          <SelectField label="Inclusion" value={inclusion ?? ""} onChange={(e) => setParam("inclusion", e.target.value || undefined)}>
            <option value="">All</option>
            {Object.entries(INCLUSION_TEXT).map(([v, t]) => <option key={v} value={v}>{t}</option>)}
          </SelectField>
        </div>
        <div className="w-48">
          <SelectField label="Verification" value={verificationStatus ?? ""}
                       onChange={(e) => setParam("verification", e.target.value || undefined)}>
            <option value="">All</option>
            <option value="VERIFIED">Verified</option>
            <option value="UNVERIFIED">Not verified</option>
            <option value="MISMATCH">Metadata mismatch</option>
            <option value="NOT_FOUND">Not found in registries</option>
            <option value="RETRACTED">Retracted</option>
          </SelectField>
        </div>
      </div>
      {list.isPending ? <Loading label="Loading sources…" />
        : list.isError ? <Alert tone="error" title="Sources could not be loaded">{describe(list.error)}</Alert>
        : items.length === 0 ? <EmptyState title="No sources">Sources are added by discovery runs and from uploaded papers.</EmptyState>
        : (
          <ul className="space-y-3" aria-label="Sources">
            {items.map((s) => <SourceCard key={s.sourceId} projectId={projectId} source={s} editable={editable} />)}
          </ul>
        )}
      {list.hasNextPage && (
        <Button variant="secondary" busy={list.isFetchingNextPage} onClick={() => void list.fetchNextPage()}>Load more</Button>
      )}
    </div>
  );
}

function SourceCard({ projectId, source: s, editable }: { projectId: string; source: Source; editable: boolean }) {
  const setInclusion = useSetInclusion(projectId);
  const link = doiUrl(s.doi) ?? s.url;
  const meta = [(s.authors ?? []).slice(0, 3).join(", ") + ((s.authors?.length ?? 0) > 3 ? " et al." : ""),
    s.year, s.venue].filter(Boolean).join(" · ");
  return (
    <li className="rounded-md border border-slate-200 bg-white p-3 text-sm">
      <div className="flex flex-wrap items-center gap-2">
        <h3 className="font-medium text-slate-900">{s.title ?? "Untitled source"}</h3>
        {s.verificationStatus && <VerificationBadge status={s.verificationStatus} />}
        <span className="rounded bg-slate-100 px-2 py-0.5 text-xs text-slate-700">
          {INCLUSION_TEXT[s.inclusion ?? ""] ?? s.inclusion}
        </span>
      </div>
      {meta && <p className="mt-1 text-xs text-slate-600">{meta}</p>}
      {link && <p className="mt-1 text-xs"><ExternalLink href={link}>{s.doi ? `doi:${s.doi}` : "Link"}</ExternalLink></p>}
      {s.relevanceReason && (
        <p className="mt-1 text-xs text-slate-700"><span className="font-medium">Agent-generated reason:</span> {s.relevanceReason}</p>
      )}
      {s.mergeStatus && <MergeProposal projectId={projectId} source={s} editable={editable} />}
      {editable && s.mergeStatus !== "MERGED" && (
        <div className="mt-2 flex flex-wrap items-center gap-2">
          {s.inclusion !== "INCLUDED" && (
            <Button variant="secondary" className="px-2 py-1 text-xs" busy={setInclusion.isPending}
                    onClick={() => setInclusion.mutate({ sourceId: s.sourceId!, inclusion: "INCLUDED" })}>
              Include
            </Button>
          )}
          {s.inclusion !== "EXCLUDED" && (
            <Button variant="ghost" className="px-2 py-1 text-xs" busy={setInclusion.isPending}
                    onClick={() => setInclusion.mutate({ sourceId: s.sourceId!, inclusion: "EXCLUDED" })}>
              Exclude
            </Button>
          )}
          {setInclusion.isError && <span role="alert" className="text-xs text-red-700">{describe(setInclusion.error)}</span>}
        </div>
      )}
    </li>
  );
}

function MergeProposal({ projectId, source: s, editable }: { projectId: string; source: Source; editable: boolean }) {
  const other = useSource(projectId, s.duplicateOfId);
  const decide = useDecideMerge(projectId);
  const otherTitle = other.data?.title ?? "another source";
  if (s.mergeStatus === "MERGED") {
    return <p className="mt-2 text-xs text-slate-700"><span aria-hidden>⇢ </span>Merged into “{otherTitle}”.</p>;
  }
  const error = decide.error instanceof ApiError && MERGE_ERRORS[decide.error.code]
    ? MERGE_ERRORS[decide.error.code] : decide.error ? describe(decide.error) : null;
  return (
    <div className="mt-2 rounded border border-amber-300 bg-amber-50 p-2 text-xs text-amber-950">
      <p><span aria-hidden>⧉ </span>Possible duplicate of “{otherTitle}” (found automatically).</p>
      {editable && (
        <div className="mt-1 flex gap-2">
          <Button className="px-2 py-1 text-xs" busy={decide.isPending && decide.variables?.decision === "CONFIRM"}
                  onClick={() => decide.mutate({ sourceId: s.sourceId!, decision: "CONFIRM" })}>Confirm merge</Button>
          <Button variant="secondary" className="px-2 py-1 text-xs"
                  busy={decide.isPending && decide.variables?.decision === "DISMISS"}
                  onClick={() => decide.mutate({ sourceId: s.sourceId!, decision: "DISMISS" })}>Keep separate</Button>
        </div>
      )}
      {error && <p role="alert" className="mt-1 text-red-800">{error}</p>}
    </div>
  );
}
