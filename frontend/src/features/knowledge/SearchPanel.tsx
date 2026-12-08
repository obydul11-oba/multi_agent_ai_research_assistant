"use client";

import { useState } from "react";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { TextField } from "@/components/ui/Field";
import { EmptyState } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import type { SearchHit } from "@/lib/api-client/types";
import { ClaimTypeBadge } from "@/lib/trust/claims";
import type { EvidenceTarget } from "@/features/evidence/EvidenceDrawer";
import { useSearch } from "./api";

const TYPES = [
  { value: "PASSAGE", label: "Document passages" },
  { value: "FINDING", label: "Findings" },
  { value: "NOTE", label: "Notes" },
] as const;

/** Ch.20.11 knowledge search: passages, findings and notes in one list, with how each hit was matched. */
export function SearchPanel({ projectId, onOpenEvidence, onOpenFinding, onOpenNotes }: {
  projectId: string;
  onOpenEvidence: (t: EvidenceTarget) => void;
  onOpenFinding: (findingId: string, reviewStatus?: string) => void;
  onOpenNotes: () => void;
}) {
  const search = useSearch(projectId);
  const [query, setQuery] = useState("");
  const [types, setTypes] = useState<string[]>(TYPES.map((t) => t.value));
  const [error, setError] = useState<string | null>(null);
  const hits = search.data?.items ?? [];
  return (
    <div className="space-y-4">
      <form role="search" className="space-y-3" onSubmit={(e) => {
        e.preventDefault();
        const q = query.trim();
        if (q.length < 2) return setError("Type at least 2 characters.");
        if (q.length > 500) return setError("Keep the search to 500 characters.");
        if (types.length === 0) return setError("Choose at least one kind of result.");
        setError(null);
        search.mutate({ query: q, types, limit: 30 });
      }}>
        <TextField label="Search this project" value={query} maxLength={500} error={error ?? undefined}
                   onChange={(e) => setQuery(e.target.value)} />
        <fieldset className="flex flex-wrap gap-4 text-sm">
          <legend className="sr-only">Kinds of result</legend>
          {TYPES.map((t) => (
            <label key={t.value} className="flex items-center gap-2">
              <input type="checkbox" className="size-4 accent-indigo-700" checked={types.includes(t.value)}
                     onChange={(e) => setTypes(e.target.checked ? [...types, t.value] : types.filter((x) => x !== t.value))} />
              {t.label}
            </label>
          ))}
        </fieldset>
        <Button type="submit" busy={search.isPending}>Search</Button>
      </form>
      {search.isError && <Alert tone="error" title="The search failed">{describe(search.error)}</Alert>}
      {search.data?.degraded && (
        <Alert tone="warning" title="Keyword search only">
          Meaning-based search is unavailable right now, so results match your words exactly.
        </Alert>
      )}
      {search.isSuccess && (hits.length === 0 ? <EmptyState title="Nothing found">Try other words.</EmptyState> : (
        <ul className="space-y-2" aria-label="Search results">
          {hits.map((h, i) => (
            <Hit key={`${h.type}-${h.chunkId ?? h.findingId ?? h.noteId ?? i}`} hit={h} onOpenEvidence={onOpenEvidence}
                 onOpenFinding={onOpenFinding} onOpenNotes={onOpenNotes} query={query} />
          ))}
        </ul>
      ))}
    </div>
  );
}

function Hit({ hit: h, query, onOpenEvidence, onOpenFinding, onOpenNotes }: {
  hit: SearchHit; query: string; onOpenEvidence: (t: EvidenceTarget) => void;
  onOpenFinding: (id: string, status?: string) => void; onOpenNotes: () => void;
}) {
  const kind = h.type === "PASSAGE" ? "Passage" : h.type === "FINDING" ? "Finding" : "Note";
  const where = h.type === "PASSAGE" ? [h.title, h.pageStart ? `p. ${h.pageStart}` : null, h.section].filter(Boolean).join(", ") : h.title;
  return (
    <li className="rounded-md border border-slate-200 bg-white p-3 text-sm">
      <div className="flex flex-wrap items-center gap-2 text-xs text-slate-600">
        <span className="rounded bg-slate-100 px-2 py-0.5 font-medium text-slate-800">{kind}</span>
        {h.type === "FINDING" && <ClaimTypeBadge type={h.findingType} />}
        {h.stale && <span className="text-amber-900">stale</span>}
        {where && <span>{where}</span>}
      </div>
      {h.snippet && <p className="mt-1 text-slate-900">{h.snippet}</p>}
      <div className="mt-1">
        {h.type === "PASSAGE" && h.chunkId && (
          <Button variant="secondary" className="px-2 py-1 text-xs"
                  onClick={() => onOpenEvidence({ chunkId: h.chunkId!, claim: `Search: ${query}` })}>Open passage</Button>
        )}
        {h.type === "FINDING" && h.findingId && (
          <Button variant="secondary" className="px-2 py-1 text-xs"
                  onClick={() => onOpenFinding(h.findingId!, h.reviewStatus)}>Open finding</Button>
        )}
        {h.type === "NOTE" && <Button variant="secondary" className="px-2 py-1 text-xs" onClick={onOpenNotes}>Open notes</Button>}
      </div>
    </li>
  );
}
