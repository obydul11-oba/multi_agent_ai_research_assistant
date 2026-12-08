"use client";

import { useId } from "react";
import { Button } from "@/components/ui/Button";
import { SelectField, TextArea, TextField } from "@/components/ui/Field";
import type { Field, FieldErrors, FormValue, FormValues } from "./model";
import { initialValues } from "./model";

export interface PickableDocument {
  documentId: string;
  filename: string;
  status: string;
}

export interface PickableDataFile {
  dataFileId: string;
  filename: string;
  rowCount?: number;
}

export interface PickableSource {
  sourceId: string;
  label: string;
}

interface Props {
  fields: Field[];
  values: FormValues;
  onChange: (values: FormValues) => void;
  errors: FieldErrors;
  documents: PickableDocument[];
  /** Ready data files of the project, for a `data_file_id` field. */
  dataFiles?: PickableDataFile[];
  /** Citable project sources, for an `allowed_source_ids` field. */
  sources?: PickableSource[];
  disabled?: boolean;
  /** Path prefix of nested fields, for error lookup. */
  prefix?: string;
}

/** Renders the fields of an agent's input schema (Ch.21.4 AgentComposer > SchemaForm, DocumentPicker). */
export function SchemaForm({ fields, values, onChange, errors, documents, dataFiles = [], sources = [], disabled,
                            prefix = "" }: Props) {
  const set = (name: string, v: FormValue) => onChange({ ...values, [name]: v });
  return (
    <div className="space-y-4">
      {fields.map((f) => (
        <FieldInput key={f.name} field={f} value={values[f.name]} onChange={(v) => set(f.name, v)}
                    errors={errors} path={prefix + f.name} documents={documents} dataFiles={dataFiles}
                    sources={sources} disabled={disabled} />
      ))}
    </div>
  );
}

function FieldInput({ field: f, value, onChange, errors, path, documents, dataFiles, sources, disabled }: {
  dataFiles: PickableDataFile[];
  sources: PickableSource[];
  field: Field;
  value: FormValue | undefined;
  onChange: (v: FormValue) => void;
  errors: FieldErrors;
  path: string;
  documents: PickableDocument[];
  disabled?: boolean;
}) {
  const error = errors[path];
  const label = f.required ? f.label : `${f.label} (optional)`;
  const hint = f.description;
  const text = typeof value === "string" ? value : "";
  switch (f.kind) {
    case "text":
      return f.multiline
        ? <TextArea label={label} hint={hint ?? (f.maxLength ? `Up to ${f.maxLength} characters.` : undefined)}
                    error={error} value={text} disabled={disabled} rows={3} maxLength={f.maxLength}
                    onChange={(e) => onChange(e.target.value)} />
        : <TextField label={label} hint={hint} error={error} value={text} disabled={disabled}
                     maxLength={f.maxLength} onChange={(e) => onChange(e.target.value)} />;
    case "number":
      return <TextField label={label} hint={hint ?? range(f)} error={error} value={text} disabled={disabled}
                        inputMode={f.integer ? "numeric" : "decimal"} onChange={(e) => onChange(e.target.value)} />;
    case "boolean":
      return <Checkbox label={f.label} hint={hint} checked={value === true} disabled={disabled}
                       onChange={(c) => onChange(c)} />;
    case "enum":
      return (
        <SelectField label={label} hint={hint} error={error} value={text} disabled={disabled}
                     onChange={(e) => onChange(e.target.value)}>
          <option value="">Choose…</option>
          {f.options?.map((o) => <option key={o} value={o}>{humanize(o)}</option>)}
        </SelectField>
      );
    case "list":
      return <TextArea label={label} hint={hint ?? "One per line."} error={error} value={text} disabled={disabled}
                       rows={3} onChange={(e) => onChange(e.target.value)} />;
    case "document":
      return (
        <SelectField label={label} hint={hint} error={error} value={text} disabled={disabled}
                     onChange={(e) => onChange(e.target.value)}>
          <option value="">None</option>
          {documents.map((d) => <option key={d.documentId} value={d.documentId}>{d.filename}</option>)}
        </SelectField>
      );
    case "dataFile":
      return (
        <SelectField label={label} hint={hint ?? (dataFiles.length === 0
          ? "No ready data file: upload a CSV file on the Documents page." : "A CSV file of this project.")}
                     error={error} value={text} disabled={disabled} onChange={(e) => onChange(e.target.value)}>
          <option value="">None</option>
          {dataFiles.map((d) => (
            <option key={d.dataFileId} value={d.dataFileId}>
              {d.filename}{d.rowCount !== undefined ? ` (${d.rowCount} rows)` : ""}
            </option>
          ))}
        </SelectField>
      );
    case "sources":
      return <SourcePicker label={label} error={error} sources={sources} disabled={disabled}
                           selected={Array.isArray(value) ? (value as string[]) : []} onChange={onChange} />;
    case "documents":
      return <DocumentPicker label={label} error={error} documents={documents} disabled={disabled}
                             max={f.maxItems} selected={Array.isArray(value) ? (value as string[]) : []}
                             onChange={onChange} />;
    case "object":
      return (
        <fieldset className="space-y-3 rounded-md border border-slate-200 p-3">
          <legend className="px-1 text-sm font-medium text-slate-800">{label}</legend>
          <SchemaForm fields={f.fields ?? []} values={(value ?? {}) as FormValues} errors={errors}
                      onChange={onChange} documents={documents} disabled={disabled} prefix={`${path}.`} />
        </fieldset>
      );
    case "objectList":
      return <ObjectList field={f} rows={Array.isArray(value) ? (value as FormValues[]) : []} onChange={onChange}
                         errors={errors} path={path} documents={documents} disabled={disabled} />;
    default:
      return <TextArea label={label} hint={hint ?? "JSON."} error={error} value={text} disabled={disabled}
                       rows={4} className="font-mono" onChange={(e) => onChange(e.target.value)} />;
  }
}

function range(f: Field): string | undefined {
  if (f.minimum !== undefined && f.maximum !== undefined) return `From ${f.minimum} to ${f.maximum}.`;
  if (f.minimum !== undefined) return `${f.minimum} or more.`;
  if (f.maximum !== undefined) return `${f.maximum} or less.`;
  return undefined;
}

/** ABSTRACT -> Abstract, LITERATURE_REVIEW -> Literature review. */
export function humanize(value: string): string {
  const t = value.replace(/_/g, " ").toLowerCase();
  return t.charAt(0).toUpperCase() + t.slice(1);
}

function Checkbox({ label, hint, checked, onChange, disabled }: {
  label: string; hint?: string; checked: boolean; onChange: (c: boolean) => void; disabled?: boolean;
}) {
  const id = useId();
  return (
    <div className="flex items-start gap-2">
      <input id={id} type="checkbox" checked={checked} disabled={disabled}
             aria-describedby={hint ? `${id}-hint` : undefined}
             className="mt-0.5 size-4 rounded border-slate-400 accent-indigo-700"
             onChange={(e) => onChange(e.target.checked)} />
      <div>
        <label htmlFor={id} className="text-sm font-medium text-slate-800">{label}</label>
        {hint && <p id={`${id}-hint`} className="text-xs text-slate-600">{hint}</p>}
      </div>
    </div>
  );
}

/** Ch.21.4 DocumentPicker: only documents agents can read (READY, PARTIAL) are offered. */
/** Project sources the writer may cite; none chosen means all citable sources (Ch.12.10). */
function SourcePicker({ label, error, sources, selected, onChange, disabled }: {
  label: string;
  error?: string;
  sources: PickableSource[];
  selected: string[];
  onChange: (ids: string[]) => void;
  disabled?: boolean;
}) {
  const id = useId();
  const toggle = (sourceId: string, on: boolean) =>
    onChange(on ? [...selected, sourceId] : selected.filter((s) => s !== sourceId));
  return (
    <fieldset aria-describedby={error ? `${id}-error` : `${id}-hint`} aria-invalid={error ? true : undefined}>
      <legend className="text-sm font-medium text-slate-800">{label}</legend>
      {sources.length === 0 ? (
        <p id={`${id}-hint`} className="mt-1 text-sm text-slate-600">
          The project has no sources yet. Add papers with Research Discovery or upload them in Documents.
        </p>
      ) : (
        <>
          <p id={`${id}-hint`} className="text-xs text-slate-600">
            {selected.length ? `${selected.length} selected.` : "None selected: every source of the project may be cited."}
          </p>
          <ul className="mt-1 max-h-40 space-y-1 overflow-y-auto rounded-md border border-slate-200 p-2">
            {sources.map((s) => (
              <li key={s.sourceId} className="flex items-center gap-2 text-sm">
                <input id={`${id}-${s.sourceId}`} type="checkbox" disabled={disabled}
                       checked={selected.includes(s.sourceId)} className="size-4 accent-indigo-700"
                       onChange={(e) => toggle(s.sourceId, e.target.checked)} />
                <label htmlFor={`${id}-${s.sourceId}`} className="truncate">{s.label}</label>
              </li>
            ))}
          </ul>
        </>
      )}
      {error && <p id={`${id}-error`} className="mt-1 text-xs font-medium text-red-700">{error}</p>}
    </fieldset>
  );
}

export function DocumentPicker({ label, error, documents, selected, onChange, disabled, max }: {
  label: string;
  error?: string;
  documents: PickableDocument[];
  selected: string[];
  onChange: (ids: string[]) => void;
  disabled?: boolean;
  max?: number;
}) {
  const id = useId();
  const toggle = (docId: string, on: boolean) =>
    onChange(on ? [...selected, docId] : selected.filter((d) => d !== docId));
  return (
    <fieldset aria-describedby={error ? `${id}-error` : `${id}-hint`} aria-invalid={error ? true : undefined}>
      <legend className="text-sm font-medium text-slate-800">{label}</legend>
      {documents.length === 0 ? (
        <p id={`${id}-hint`} className="mt-1 text-sm text-slate-600">
          No documents are ready yet. Upload PDFs in Documents first.
        </p>
      ) : (
        <>
          <p id={`${id}-hint`} className="text-xs text-slate-600">
            {selected.length} selected{max ? ` (up to ${max})` : ""}.
          </p>
          <ul className="mt-1 max-h-40 space-y-1 overflow-y-auto rounded-md border border-slate-200 p-2">
            {documents.map((d) => (
              <li key={d.documentId} className="flex items-center gap-2 text-sm">
                <input id={`${id}-${d.documentId}`} type="checkbox" disabled={disabled}
                       checked={selected.includes(d.documentId)} className="size-4 accent-indigo-700"
                       onChange={(e) => toggle(d.documentId, e.target.checked)} />
                <label htmlFor={`${id}-${d.documentId}`} className="truncate">{d.filename}</label>
                {d.status === "PARTIAL" && <span className="text-xs text-amber-800">(partly extracted)</span>}
              </li>
            ))}
          </ul>
        </>
      )}
      {error && <p id={`${id}-error`} className="mt-1 text-xs font-medium text-red-700">{error}</p>}
    </fieldset>
  );
}

function ObjectList({ field: f, rows, onChange, errors, path, documents, disabled }: {
  field: Field;
  rows: FormValues[];
  onChange: (rows: FormValues[]) => void;
  errors: FieldErrors;
  path: string;
  documents: PickableDocument[];
  disabled?: boolean;
}) {
  const error = errors[path];
  return (
    <fieldset className="space-y-3 rounded-md border border-slate-200 p-3">
      <legend className="px-1 text-sm font-medium text-slate-800">{f.required ? f.label : `${f.label} (optional)`}</legend>
      {rows.map((row, i) => (
        <div key={i} className="space-y-3 rounded border border-slate-100 bg-slate-50 p-3">
          <p className="text-xs font-medium text-slate-700">{f.label} {i + 1}</p>
          <SchemaForm fields={f.fields ?? []} values={row} errors={errors} documents={documents} disabled={disabled}
                      prefix={`${path}.${i}.`} onChange={(v) => onChange(rows.map((r, j) => (j === i ? v : r)))} />
          <Button variant="ghost" disabled={disabled} onClick={() => onChange(rows.filter((_, j) => j !== i))}>
            Remove {f.label.toLowerCase()} {i + 1}
          </Button>
        </div>
      ))}
      <Button variant="secondary" disabled={disabled || (f.maxItems !== undefined && rows.length >= f.maxItems)}
              onClick={() => onChange([...rows, initialValues(f.fields ?? [])])}>
        Add {f.label.toLowerCase()}
      </Button>
      {error && <p className="text-xs font-medium text-red-700">{error}</p>}
    </fieldset>
  );
}
