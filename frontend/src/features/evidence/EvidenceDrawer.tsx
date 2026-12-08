"use client";

import { useState } from "react";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { Drawer } from "@/components/ui/Drawer";
import { Loading } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import type { Evidence } from "@/lib/api-client/types";
import { VerificationBadge, verdictText } from "@/lib/trust/claims";
import { doiUrl, ExternalLink } from "@/lib/trust/ExternalLink";
import { locate } from "@/lib/trust/SafeMarkdown";
import { openDocument, useDocumentStatus } from "@/features/documents/api";
import { useFinding, usePassage, useSource } from "@/features/knowledge/api";

/** What a citation points at: a passage, the quote cited from it, and the checked evidence row when there is one. */
export interface EvidenceTarget {
  chunkId: string;
  quote?: string;
  evidence?: Evidence;
  /** The finding whose checked evidence row to show, when `evidence` is not given. */
  findingId?: string;
  /** What the evidence is for, e.g. the claim statement. */
  claim?: string;
}

/**
 * Ch.24.6 evidence drawer: the bibliographic record with its verification status, the quote highlighted in its
 * passage, page and section, the document's extraction warnings, and a link that opens the stored PDF at the page.
 */
export function EvidenceDrawer({ projectId, target, onClose }: {
  projectId: string; target: EvidenceTarget | null; onClose: () => void;
}) {
  return (
    <Drawer open={!!target} onOpenChange={(o) => !o && onClose()} title="Evidence">
      {target && <EvidenceBody projectId={projectId} target={target} />}
    </Drawer>
  );
}

function EvidenceBody({ projectId, target }: { projectId: string; target: EvidenceTarget }) {
  const passage = usePassage(projectId, target.chunkId);
  const finding = useFinding(projectId, target.evidence ? undefined : target.findingId);
  const ev = target.evidence ?? finding.data?.evidence?.find((e) => e.chunkId === target.chunkId);
  const source = useSource(projectId, ev?.sourceId);
  const documentId = passage.data?.documentId ?? ev?.documentId;
  const status = useDocumentStatus(projectId, documentId ?? "", !!documentId);
  const [openError, setOpenError] = useState<string | null>(null);
  const quote = target.quote ?? ev?.quote;
  const page = ev?.page ?? passage.data?.pageStart;
  const section = ev?.section ?? passage.data?.section;
  const title = ev?.title ?? source.data?.title ?? passage.data?.filename;
  const verification = ev?.verificationStatus ?? source.data?.verificationStatus;
  const doi = ev?.doi ?? source.data?.doi;
  const url = ev?.url ?? source.data?.url;
  const authors = ev?.authors ?? source.data?.authors ?? [];
  const year = ev?.year ?? source.data?.year;

  return (
    <div className="space-y-5 text-sm">
      {target.claim && <p className="text-slate-700"><span className="font-medium">For:</span> {target.claim}</p>}
      <section aria-label="Source">
        <h3 className="font-semibold text-slate-900">{title ?? "Document"}</h3>
        {(authors.length > 0 || year) && (
          <p className="text-slate-700">{authors.slice(0, 6).join(", ")}{authors.length > 6 ? ", et al." : ""}{year ? ` (${year})` : ""}</p>
        )}
        <div className="mt-1 flex flex-wrap items-center gap-2">
          {verification && <VerificationBadge status={verification} />}
          {doi && <ExternalLink href={doiUrl(doi)}>DOI {doi}</ExternalLink>}
          {!doi && url && <ExternalLink href={url}>Publisher page</ExternalLink>}
        </div>
      </section>

      {ev?.supportVerdict && (
        <p className={ev.supportVerdict === "SUPPORTS" ? "text-slate-800" : "font-medium text-amber-900"}>
          {verdictText(ev.supportVerdict)}
        </p>
      )}
      {ev && ev.quoteLocated === false && (
        <Alert tone="warning" title="Quote not found">The cited words were not found in this passage.</Alert>
      )}

      <section aria-label="Passage">
        <p className="mb-1 text-xs font-medium tracking-wide text-slate-600 uppercase">
          Page {page ?? "?"}{passage.data && passage.data.pageEnd !== passage.data.pageStart ? `–${passage.data.pageEnd}` : ""}
          {section ? ` · ${section}` : ""}
        </p>
        {passage.isPending ? <Loading label="Loading the passage…" />
          : passage.isError ? <Alert tone="error" title="The passage could not be loaded">{describe(passage.error)}</Alert>
          : <PassageText text={passage.data.text ?? ""} quote={quote} />}
        {passage.data && passage.data.current === false && (
          <p className="mt-2 text-xs text-amber-900">This passage is from an earlier version of the document.</p>
        )}
      </section>

      {(status.data?.warnings ?? []).length > 0 && (
        <section aria-label="Extraction warnings">
          <h3 className="text-xs font-medium tracking-wide text-slate-600 uppercase">Extraction warnings</h3>
          <ul className="list-disc pl-5 text-amber-900">{status.data!.warnings!.map((w) => <li key={w}>{w}</li>)}</ul>
        </section>
      )}

      {documentId && (
        <div className="space-y-2">
          <Button variant="secondary" onClick={() => openDocument(projectId, documentId, page, passage.data?.versionNo)
            .catch((e) => setOpenError(describe(e)))}>
            Open the PDF at page {page ?? 1}
          </Button>
          {openError && <p role="alert" className="text-red-700">{openError}</p>}
        </div>
      )}
    </div>
  );
}

/** The passage with the cited quote highlighted; when the quote is not found, the quote is shown on its own. */
export function PassageText({ text, quote }: { text: string; quote?: string }) {
  const parts = quote ? locate(text, quote) : null;
  return (
    <div className="space-y-2">
      <blockquote className="rounded border border-slate-200 bg-slate-50 p-3 whitespace-pre-wrap text-slate-900">
        {parts ? <>{parts[0]}<mark className="bg-yellow-200 px-0.5">{parts[1]}</mark>{parts[2]}</> : text}
      </blockquote>
      {quote && !parts && <p className="text-xs text-slate-700"><span className="font-medium">Cited words:</span> “{quote}”</p>}
    </div>
  );
}
