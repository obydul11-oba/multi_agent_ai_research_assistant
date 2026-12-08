"use client";

import { useParams } from "next/navigation";
import { useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { Dialog } from "@/components/ui/Dialog";
import { Badge, EmptyState, Loading, PageHeader } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import type { DocumentRow } from "@/lib/api-client/types";
import { keys } from "@/lib/query";
import { DataFilesPanel } from "@/features/data/DataFilesPanel";
import { canEdit, useProject } from "@/features/projects/api";
import { openDocument, useDeleteDocument, useDocuments, useDocumentStatus } from "./api";
import { uploadError, uploadPdf, type UploadStep } from "./upload";

const STATUS_TEXT: Record<string, string> = {
  PENDING_UPLOAD: "Waiting for the file",
  UPLOADED: "Queued for processing",
  PROCESSING: "Processing",
  READY: "Ready",
  PARTIAL: "Partly extracted",
  FAILED: "Failed",
};

const STEP_TEXT: Record<UploadStep, string> = {
  checking: "Checking", hashing: "Reading the file", registering: "Registering", uploading: "Uploading",
  finishing: "Finishing", done: "Uploaded", failed: "Failed",
};

interface Upload {
  key: string;
  name: string;
  step: UploadStep;
  error?: string;
}

/** Ch.21.2 #8 Document library: upload, status, warnings. PDFs open in a new tab through a short-lived link. */
export function DocumentsPage() {
  const { id: projectId } = useParams<{ id: string }>();
  const project = useProject(projectId);
  const docs = useDocuments(projectId);
  const editable = canEdit(project.data);
  const [deleting, setDeleting] = useState<DocumentRow | null>(null);
  const [openError, setOpenError] = useState<string | null>(null);

  return (
    <div className="max-w-5xl">
      <PageHeader title="Documents" description="PDFs that agents can read. Each is checked, split and indexed after upload." />
      {editable && <UploadDropzone projectId={projectId} />}
      {openError && <div className="mb-4"><Alert tone="error" title="The file could not be opened">{openError}</Alert></div>}
      {docs.isPending ? <Loading label="Loading documents…" />
        : docs.isError ? <Alert tone="error" title="Documents could not be loaded">{describe(docs.error)}</Alert>
        : docs.data.length === 0 ? (
          <EmptyState title="No documents yet">
            {editable ? "Upload PDFs above to give agents something to read." : "An editor can upload PDFs."}
          </EmptyState>
        ) : (
          <table className="w-full border-collapse overflow-hidden rounded-md border border-slate-200 bg-white text-sm">
            <caption className="sr-only">Documents in this project</caption>
            <thead className="bg-slate-50 text-left text-slate-700">
              <tr>
                <th scope="col" className="px-3 py-2 font-medium">File</th>
                <th scope="col" className="px-3 py-2 font-medium">Status</th>
                <th scope="col" className="px-3 py-2 font-medium">Pages</th>
                <th scope="col" className="px-3 py-2 font-medium">Size</th>
                <th scope="col" className="px-3 py-2 font-medium"><span className="sr-only">Actions</span></th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-200">
              {docs.data.map((d) => (
                <DocumentRowView key={d.documentId} projectId={projectId} doc={d} editable={editable}
                                 onDelete={() => setDeleting(d)} onOpenError={setOpenError} />
              ))}
            </tbody>
          </table>
        )}
      {deleting && <DeleteDocument projectId={projectId} doc={deleting} onClose={() => setDeleting(null)} />}
      <DataFilesPanel projectId={projectId} editable={editable} />
    </div>
  );
}

function DocumentRowView({ projectId, doc, editable, onDelete, onOpenError }: {
  projectId: string; doc: DocumentRow; editable: boolean; onDelete: () => void; onOpenError: (m: string) => void;
}) {
  const [expanded, setExpanded] = useState(false);
  const needsDetail = doc.status === "FAILED" || doc.status === "PARTIAL" || (doc.warningCount ?? 0) > 0;
  const status = useDocumentStatus(projectId, doc.documentId!, expanded);
  const label = STATUS_TEXT[doc.status ?? ""] ?? doc.status;
  return (
    <>
      <tr>
        <td className="max-w-xs truncate px-3 py-2 font-medium text-slate-900" title={doc.filename}>{doc.filename}</td>
        <td className="px-3 py-2">
          <span className="flex flex-wrap items-center gap-2">
            {doc.status === "FAILED" || doc.status === "PARTIAL" ? <Badge tone="warning">{label}</Badge> : label}
            {(doc.warningCount ?? 0) > 0 && (
              <span className="text-xs text-amber-900">
                {doc.warningCount} {doc.warningCount === 1 ? "warning" : "warnings"}
              </span>
            )}
          </span>
        </td>
        <td className="px-3 py-2">{doc.pageCount ?? "–"}</td>
        <td className="px-3 py-2">{size(doc.sizeBytes)}</td>
        <td className="px-3 py-2">
          <span className="flex justify-end gap-1">
            {needsDetail && (
              <Button variant="ghost" aria-expanded={expanded} onClick={() => setExpanded((v) => !v)}>
                {expanded ? "Hide details" : "Details"}<span className="sr-only"> for {doc.filename}</span>
              </Button>
            )}
            {doc.status !== "PENDING_UPLOAD" && (
              <Button variant="ghost" onClick={() => openDocument(projectId, doc.documentId!)
                .catch((e) => onOpenError(describe(e)))}>
                Open<span className="sr-only"> {doc.filename}</span>
              </Button>
            )}
            {editable && (
              <Button variant="ghost" onClick={onDelete}>
                Delete<span className="sr-only"> {doc.filename}</span>
              </Button>
            )}
          </span>
        </td>
      </tr>
      {expanded && (
        <tr>
          <td colSpan={5} className="bg-slate-50 px-3 py-2 text-sm">
            {status.isPending ? "Loading…" : status.isError ? describe(status.error) : (
              <div className="space-y-1">
                {status.data.errorMessage && <p><span className="font-medium">Problem:</span> {status.data.errorMessage}</p>}
                {(status.data.warnings ?? []).length > 0 && (
                  <ul className="list-disc pl-5">
                    {status.data.warnings!.map((w) => <li key={w}>{w}</li>)}
                  </ul>
                )}
                {!status.data.errorMessage && (status.data.warnings ?? []).length === 0 && <p>No problems were reported.</p>}
              </div>
            )}
          </td>
        </tr>
      )}
    </>
  );
}

function size(bytes?: number): string {
  if (bytes === undefined) return "–";
  return bytes < 1024 * 1024 ? `${Math.max(1, Math.round(bytes / 1024))} KB` : `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

/** Ch.21.4 UploadDropzone: drop or choose PDFs; each file uploads on its own and reports its step. */
function UploadDropzone({ projectId }: { projectId: string }) {
  const qc = useQueryClient();
  const input = useRef<HTMLInputElement>(null);
  const [uploads, setUploads] = useState<Upload[]>([]);
  const [over, setOver] = useState(false);

  const update = (key: string, patch: Partial<Upload>) =>
    setUploads((list) => list.map((u) => (u.key === key ? { ...u, ...patch } : u)));

  const start = (files: FileList | null) => {
    if (!files) return;
    for (const file of Array.from(files)) {
      const key = crypto.randomUUID();
      setUploads((list) => [...list, { key, name: file.name, step: "checking" }]);
      uploadPdf(projectId, file, (step) => update(key, { step }))
        .then((r) => update(key, r.error ? { step: "failed", error: r.error } : { step: "done" }))
        .catch((e) => update(key, { step: "failed", error: uploadError(e) }))
        .finally(() => void qc.invalidateQueries({ queryKey: keys.documents(projectId) }));
    }
  };

  return (
    <div className="mb-6">
      <div
        onDragOver={(e) => { e.preventDefault(); setOver(true); }}
        onDragLeave={() => setOver(false)}
        onDrop={(e) => { e.preventDefault(); setOver(false); start(e.dataTransfer.files); }}
        className={`rounded-lg border-2 border-dashed px-6 py-8 text-center ${over ? "border-indigo-500 bg-indigo-50" : "border-slate-300 bg-white"}`}
      >
        <p className="text-sm text-slate-700">Drop PDF files here, or</p>
        <Button variant="secondary" className="mt-2" onClick={() => input.current?.click()}>Choose PDF files</Button>
        <input ref={input} type="file" accept="application/pdf,.pdf" multiple className="sr-only" tabIndex={-1}
               aria-label="PDF files to upload"
               onChange={(e) => { start(e.target.files); e.target.value = ""; }} />
        <p className="mt-2 text-xs text-slate-600">PDF only, up to 50 MB each.</p>
      </div>
      {uploads.length > 0 && (
        <ul aria-label="Uploads" aria-live="polite" className="mt-3 space-y-1 text-sm">
          {uploads.map((u) => (
            <li key={u.key} className="flex flex-wrap items-center gap-2">
              <span className="font-medium">{u.name}</span>
              <span className={u.step === "failed" ? "text-red-700" : "text-slate-600"}>
                {u.step === "failed" ? `Failed: ${u.error}` : STEP_TEXT[u.step]}
              </span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

function DeleteDocument({ projectId, doc, onClose }: { projectId: string; doc: DocumentRow; onClose: () => void }) {
  const del = useDeleteDocument(projectId);
  const [done, setDone] = useState<number | null>(null);
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()} title={`Delete ${doc.filename}?`}
            description="The file and its passages are removed. Findings that cite it are marked for review.">
      {done !== null ? (
        <div className="space-y-3">
          <Alert tone="success" title="Deleted">
            {done === 0 ? "No findings cited this document." : `${done} ${done === 1 ? "finding" : "findings"} now need review.`}
          </Alert>
          <Button onClick={onClose}>Close</Button>
        </div>
      ) : (
        <div className="space-y-3">
          {del.isError && <Alert tone="error" title="It could not be deleted">{describe(del.error)}</Alert>}
          <div className="flex justify-end gap-2">
            <Button variant="secondary" onClick={onClose}>Keep it</Button>
            <Button variant="danger" busy={del.isPending}
                    onClick={() => del.mutate(doc.documentId!, { onSuccess: (r) => setDone(r.affectedFindings ?? 0) })}>
              Delete document
            </Button>
          </div>
        </div>
      )}
    </Dialog>
  );
}
