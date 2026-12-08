"use client";

import { useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { Badge, EmptyState, Loading } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import type { DataFileRow } from "@/lib/api-client/types";
import { keys } from "@/lib/query";
import type { UploadStep } from "@/features/documents/upload";
import { useDataFiles, useDeleteDataFile } from "./api";
import { dataUploadError, uploadCsv } from "./upload";

const STATUS_TEXT: Record<string, string> = { PENDING: "Waiting for the file", READY: "Ready", FAILED: "Rejected" };
const STEP_TEXT: Record<UploadStep, string> = {
  checking: "Checking", hashing: "Reading the file", registering: "Registering", uploading: "Uploading",
  finishing: "Checking the table", done: "Ready", failed: "Failed",
};
const TYPE_TEXT: Record<string, string> = {
  INTEGER: "whole number", NUMBER: "number", BOOLEAN: "yes/no", TEXT: "text", EMPTY: "empty",
};

/**
 * FR-18 tabular data: CSV files the Statistical Analysis Agent computes on. The Core checks each file and shows its
 * profile (rows, and per column the type it found, missing and distinct values) so the person can see what agents
 * will read.
 */
export function DataFilesPanel({ projectId, editable }: { projectId: string; editable: boolean }) {
  const files = useDataFiles(projectId);
  const del = useDeleteDataFile(projectId);
  return (
    <section aria-labelledby="data-files-h" className="mt-10">
      <h2 id="data-files-h" className="mb-1 text-lg font-semibold">Data files</h2>
      <p className="mb-3 text-sm text-slate-600">
        CSV tables for statistical analysis. Agents compute on them with fixed statistical functions; they never
        change them.
      </p>
      {editable && <CsvUpload projectId={projectId} />}
      {del.isError && <div className="mb-3"><Alert tone="error" title="It could not be deleted">{describe(del.error)}</Alert></div>}
      {files.isPending ? <Loading label="Loading data files…" />
        : files.isError ? <Alert tone="error" title="Data files could not be loaded">{describe(files.error)}</Alert>
        : files.data.length === 0 ? (
          <EmptyState title="No data files yet">
            {editable ? "Upload a CSV file to analyse it with the Statistical Analysis Agent." : "An editor can upload CSV files."}
          </EmptyState>
        ) : (
          <ul className="space-y-2" aria-label="Data files">
            {files.data.map((f) => (
              <DataFileItem key={f.dataFileId} file={f} editable={editable} deleting={del.isPending}
                            onDelete={() => del.mutate(f.dataFileId!)} />
            ))}
          </ul>
        )}
    </section>
  );
}

function DataFileItem({ file: f, editable, deleting, onDelete }: {
  file: DataFileRow; editable: boolean; deleting: boolean; onDelete: () => void;
}) {
  const [open, setOpen] = useState(false);
  const columns = f.columns ?? [];
  return (
    <li className="rounded-md border border-slate-200 bg-white p-3 text-sm">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-medium text-slate-900">{f.filename}</span>
        {f.status === "READY" ? <span className="text-slate-600">{STATUS_TEXT.READY}</span>
          : <Badge tone="warning">{STATUS_TEXT[f.status ?? ""] ?? f.status}</Badge>}
        {f.status === "READY" && (
          <span className="text-xs text-slate-600">{f.rowCount} rows · {columns.length} columns</span>
        )}
        <span className="ml-auto flex gap-1">
          {columns.length > 0 && (
            <Button variant="ghost" aria-expanded={open} onClick={() => setOpen((v) => !v)}>
              {open ? "Hide columns" : "Columns"}<span className="sr-only"> of {f.filename}</span>
            </Button>
          )}
          {editable && (
            <Button variant="ghost" busy={deleting} onClick={onDelete}>
              Delete<span className="sr-only"> {f.filename}</span>
            </Button>
          )}
        </span>
      </div>
      {f.status === "FAILED" && f.failureReason && <p className="mt-1 text-red-700">{f.failureReason}</p>}
      {open && (
        <table className="mt-2 w-full text-left text-xs">
          <caption className="sr-only">Columns of {f.filename}</caption>
          <thead><tr className="border-b border-slate-200 text-slate-600">
            <th scope="col" className="py-1 pr-3">Column</th><th scope="col" className="py-1 pr-3">Type</th>
            <th scope="col" className="py-1 pr-3">Missing</th><th scope="col" className="py-1">Distinct</th>
          </tr></thead>
          <tbody>{columns.map((c) => (
            <tr key={c.name} className="border-b border-slate-100">
              <td className="py-1 pr-3 font-medium">{c.name}</td><td className="py-1 pr-3">{TYPE_TEXT[c.type ?? ""] ?? c.type}</td>
              <td className="py-1 pr-3">{c.missing}</td><td className="py-1">{c.distinct}{c.distinct === 1000 ? "+" : ""}</td>
            </tr>
          ))}</tbody>
        </table>
      )}
    </li>
  );
}

function CsvUpload({ projectId }: { projectId: string }) {
  const qc = useQueryClient();
  const input = useRef<HTMLInputElement>(null);
  const [state, setState] = useState<{ name: string; step: UploadStep; error?: string } | null>(null);
  const start = (file: File | undefined) => {
    if (!file) return;
    setState({ name: file.name, step: "checking" });
    uploadCsv(projectId, file, (step) => setState({ name: file.name, step }))
      .then((r) => setState({ name: file.name, step: r.error ? "failed" : "done", error: r.error }))
      .catch((e) => setState({ name: file.name, step: "failed", error: dataUploadError(e) }))
      .finally(() => void qc.invalidateQueries({ queryKey: keys.dataFiles(projectId) }));
  };
  return (
    <div className="mb-4 flex flex-wrap items-center gap-3">
      <Button variant="secondary" onClick={() => input.current?.click()}>Upload a CSV file</Button>
      <input ref={input} type="file" accept=".csv,text/csv" className="sr-only" tabIndex={-1} aria-label="CSV file to upload"
             onChange={(e) => { start(e.target.files?.[0]); e.target.value = ""; }} />
      <span className="text-xs text-slate-600">CSV (UTF-8) with a header row, up to 10 MB.</span>
      {state && (
        <p aria-live="polite" className={`w-full text-sm ${state.step === "failed" ? "text-red-700" : "text-slate-700"}`}>
          {state.name}: {state.step === "failed" ? `Failed: ${state.error}` : STEP_TEXT[state.step]}
        </p>
      )}
    </div>
  );
}
