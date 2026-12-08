/**
 * The composer's form, generated from an agent's input JSON Schema (blueprint Ch.21.3: "input form generated from the
 * agent's input schema"). Pure functions: describe the fields, give their starting values, and turn what the person
 * typed into the agent input, with the checks that can be made in the browser. The Core validates again on start.
 *
 * Supported: strings (single or multi-line), integers and numbers, booleans, enums, string lists (one per line),
 * document pickers (`document_ids`, `document_id`), a source picker (`allowed_source_ids`), nested objects, lists of objects, and a JSON box for anything
 * else (free-form objects).
 */

export type JsonSchema = Record<string, unknown>;

export type FieldKind =
  | "text" | "number" | "boolean" | "enum" | "list" | "documents" | "document" | "dataFile" | "sources" | "object"
  | "objectList" | "json";

export interface Field {
  name: string;
  label: string;
  kind: FieldKind;
  required: boolean;
  description?: string;
  multiline?: boolean;
  minLength?: number;
  maxLength?: number;
  minimum?: number;
  maximum?: number;
  integer?: boolean;
  options?: string[];
  minItems?: number;
  maxItems?: number;
  fields?: Field[];
  default?: unknown;
}

export type FormValue = string | boolean | string[] | FormValues | FormValues[];
export interface FormValues {
  [name: string]: FormValue;
}

export type FieldErrors = Record<string, string>;

/** Fields given as document ids: the composer shows a picker of the project's usable documents. */
const DOCUMENT_LISTS = new Set(["document_ids"]);
const DOCUMENT_ONE = new Set(["document_id"]);
/** A field given as a data file id (FR-18): the composer shows a picker of the project's ready CSV files. */
const DATA_FILE = new Set(["data_file_id"]);
/** Fields given as project source ids (Ch.12.10 "allowed sources"): a picker of the project's citable sources. */
const SOURCE_LISTS = new Set(["allowed_source_ids"]);

/** A string longer than this gets a text area. */
const MULTILINE_FROM = 500;

// ---- describing the fields -----------------------------------------------------------------------------------------

export function fieldsOf(schema: JsonSchema | undefined): Field[] {
  if (!schema) return [];
  return objectFields(schema, schema);
}

function objectFields(node: JsonSchema, root: JsonSchema): Field[] {
  const props = (node.properties ?? {}) as Record<string, JsonSchema>;
  const required = new Set((node.required ?? []) as string[]);
  return Object.entries(props).map(([name, prop]) => field(name, prop, required.has(name), root));
}

function field(name: string, raw: JsonSchema, required: boolean, root: JsonSchema): Field {
  const s = unwrap(raw, root);
  const base: Field = {
    name,
    // The property's own title only: a referenced definition's title names its type (e.g. "SectionType"), not the field.
    label: label(name, raw.title),
    kind: "json",
    required,
    description: str(raw.description ?? s.description),
    default: raw.default ?? s.default,
  };
  const type = s.type;
  if (Array.isArray(s.enum)) {
    return { ...base, kind: "enum", options: s.enum.map(String) };
  }
  if (type === "string") {
    if (DOCUMENT_ONE.has(name)) return { ...base, kind: "document" };
    if (DATA_FILE.has(name)) return { ...base, kind: "dataFile" };
    const maxLength = num(s.maxLength);
    return { ...base, kind: "text", minLength: num(s.minLength), maxLength,
             multiline: maxLength === undefined || maxLength > MULTILINE_FROM };
  }
  if (type === "integer" || type === "number") {
    return { ...base, kind: "number", integer: type === "integer", minimum: num(s.minimum), maximum: num(s.maximum) };
  }
  if (type === "boolean") return { ...base, kind: "boolean" };
  if (type === "array") {
    const items = unwrap((s.items ?? {}) as JsonSchema, root);
    const bounds = { minItems: num(s.minItems), maxItems: num(s.maxItems) };
    if (DOCUMENT_LISTS.has(name)) return { ...base, ...bounds, kind: "documents" };
    if (SOURCE_LISTS.has(name)) return { ...base, ...bounds, kind: "sources" };
    if (items.type === "string" && !Array.isArray(items.enum)) return { ...base, ...bounds, kind: "list" };
    if (items.type === "object" && items.properties) {
      return { ...base, ...bounds, kind: "objectList", fields: objectFields(items, root) };
    }
    return base;
  }
  if (type === "object" && s.properties) return { ...base, kind: "object", fields: objectFields(s, root) };
  return base;
}

/** Follows a local `$ref` and drops the `null` branch of an optional value (`anyOf: [X, {type: null}]`). */
function unwrap(node: JsonSchema, root: JsonSchema): JsonSchema {
  let s = node;
  for (let i = 0; i < 5; i++) {
    if (typeof s.$ref === "string" && s.$ref.startsWith("#/")) {
      const target = s.$ref.slice(2).split("/").reduce<unknown>(
        (acc, key) => (acc && typeof acc === "object" ? (acc as JsonSchema)[key] : undefined), root);
      s = { ...((target ?? {}) as JsonSchema), ...omit(s, "$ref") };
      continue;
    }
    if (Array.isArray(s.anyOf)) {
      const branches = (s.anyOf as JsonSchema[]).filter((b) => b.type !== "null");
      if (branches.length === 1) {
        s = { ...branches[0], ...omit(s, "anyOf") };
        continue;
      }
    }
    break;
  }
  return s;
}

function omit(o: JsonSchema, key: string): JsonSchema {
  const copy = { ...o };
  delete copy[key];
  return copy;
}

/** "Focus Question" or focus_question -> "Focus question". */
function label(name: string, title: unknown): string {
  const text = typeof title === "string" && title.trim() ? title : name.replace(/_/g, " ");
  const lower = text.trim().toLowerCase();
  return lower.charAt(0).toUpperCase() + lower.slice(1);
}

function str(v: unknown): string | undefined {
  return typeof v === "string" && v.trim() ? v : undefined;
}

function num(v: unknown): number | undefined {
  return typeof v === "number" && Number.isFinite(v) ? v : undefined;
}

/** The free-text field the composer shows first and largest: the longest required text, else the first text. */
export function mainField(fields: Field[]): Field | undefined {
  const texts = fields.filter((f) => f.kind === "text");
  const required = texts.filter((f) => f.required);
  const pool = required.length > 0 ? required : texts;
  return pool.reduce<Field | undefined>((best, f) =>
    !best || (f.maxLength ?? Infinity) > (best.maxLength ?? Infinity) ? f : best, undefined);
}

// ---- values --------------------------------------------------------------------------------------------------------

export function initialValues(fields: Field[]): FormValues {
  return Object.fromEntries(fields.map((f) => [f.name, initial(f)]));
}

function initial(f: Field): FormValue {
  switch (f.kind) {
    case "boolean":
      return typeof f.default === "boolean" ? f.default : false;
    case "number":
      return typeof f.default === "number" ? String(f.default) : "";
    case "list":
      return Array.isArray(f.default) ? f.default.map(String).join("\n") : "";
    case "documents":
    case "sources":
      return [];
    case "object":
      return initialValues(f.fields ?? []);
    case "objectList":
      return (f.minItems ?? 0) > 0 ? [initialValues(f.fields ?? [])] : [];
    case "json":
      return f.default && typeof f.default === "object" ? JSON.stringify(f.default, null, 2) : "";
    default:
      return typeof f.default === "string" ? f.default : "";
  }
}

export interface Built {
  input: Record<string, unknown>;
  errors: FieldErrors;
}

/** The agent input and any errors, keyed by field path (`constraints.time`, `variables.0.name`). */
export function buildInput(fields: Field[], values: FormValues): Built {
  const errors: FieldErrors = {};
  const input = collect(fields, values, "", errors);
  return { input, errors };
}

function collect(fields: Field[], values: FormValues, prefix: string, errors: FieldErrors): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const f of fields) {
    const v = convert(f, values[f.name], prefix + f.name, errors);
    if (v !== undefined) out[f.name] = v;
  }
  return out;
}

const plural = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

function convert(f: Field, value: FormValue | undefined, path: string, errors: FieldErrors): unknown {
  const missing = () => {
    if (f.required) errors[path] = "Required.";
    return undefined;
  };
  switch (f.kind) {
    case "boolean":
      return value === true;
    case "text": {
      const t = typeof value === "string" ? value.trim() : "";
      if (!t) return missing();
      if (f.minLength !== undefined && t.length < f.minLength) {
        errors[path] = `Write at least ${plural(f.minLength, "character")}.`;
      } else if (f.maxLength !== undefined && t.length > f.maxLength) {
        errors[path] = `Keep it to ${plural(f.maxLength, "character")}.`;
      }
      return t;
    }
    case "enum":
    case "document":
    case "dataFile": {
      const t = typeof value === "string" ? value : "";
      return t ? t : missing();
    }
    case "number": {
      const t = typeof value === "string" ? value.trim() : "";
      if (!t) return missing();
      const n = Number(t);
      if (!Number.isFinite(n) || (f.integer && !Number.isInteger(n))) {
        errors[path] = f.integer ? "Enter a whole number." : "Enter a number.";
        return undefined;
      }
      if (f.minimum !== undefined && n < f.minimum) errors[path] = `Enter ${f.minimum} or more.`;
      else if (f.maximum !== undefined && n > f.maximum) errors[path] = `Enter ${f.maximum} or less.`;
      return n;
    }
    case "list": {
      const items = typeof value === "string"
        ? value.split("\n").map((s) => s.trim()).filter(Boolean) : [];
      return items.length === 0 && !f.required && !f.minItems ? undefined : counted(f, items, path, errors, "item");
    }
    case "documents": {
      const ids = Array.isArray(value) ? (value as string[]) : [];
      return counted(f, ids, path, errors, "document");
    }
    case "sources": {
      const ids = Array.isArray(value) ? (value as string[]) : [];
      return ids.length === 0 && !f.required ? undefined : counted(f, ids, path, errors, "source");
    }
    case "object": {
      const nested = collect(f.fields ?? [], (value ?? {}) as FormValues, `${path}.`, errors);
      return Object.keys(nested).length === 0 && !f.required ? undefined : nested;
    }
    case "objectList": {
      const rows = Array.isArray(value) ? (value as FormValues[]) : [];
      const built = rows.map((row, i) => collect(f.fields ?? [], row, `${path}.${i}.`, errors));
      return counted(f, built, path, errors, "row");
    }
    default: {
      const t = typeof value === "string" ? value.trim() : "";
      if (!t) return missing();
      try {
        return JSON.parse(t);
      } catch {
        errors[path] = "This is not valid JSON.";
        return undefined;
      }
    }
  }
}

function counted<T>(f: Field, items: T[], path: string, errors: FieldErrors, noun: string): T[] | undefined {
  const min = f.minItems ?? (f.required ? 1 : 0);
  if (items.length < min) {
    errors[path] = noun === "document" ? `Choose at least ${plural(min, "document")}.` : `Add at least ${plural(min, noun)}.`;
  } else if (f.maxItems !== undefined && items.length > f.maxItems) {
    errors[path] = `Choose no more than ${plural(f.maxItems, noun)}.`;
  }
  return items;
}

/** Document ids the input refers to, for the context panel and the message's attachments. */
export function documentIds(fields: Field[], values: FormValues): string[] {
  const ids: string[] = [];
  for (const f of fields) {
    const v = values[f.name];
    if (f.kind === "documents" && Array.isArray(v)) ids.push(...(v as string[]));
    if (f.kind === "document" && typeof v === "string" && v) ids.push(v);
  }
  return [...new Set(ids)];
}

/** Form values for an existing input (e.g. a handoff's proposed input, Ch.14.3), starting from the defaults. */
export function valuesFromInput(fields: Field[], input: Record<string, unknown> | undefined): FormValues {
  const values = initialValues(fields);
  if (!input) return values;
  for (const f of fields) {
    const v = input[f.name];
    if (v === undefined || v === null) continue;
    values[f.name] = toValue(f, v) ?? values[f.name];
  }
  return values;
}

function toValue(f: Field, v: unknown): FormValue | undefined {
  switch (f.kind) {
    case "boolean": return typeof v === "boolean" ? v : undefined;
    case "number": return typeof v === "number" ? String(v) : undefined;
    case "list": return Array.isArray(v) ? v.map(String).join("\n") : undefined;
    case "documents":
    case "sources": return Array.isArray(v) ? v.map(String) : undefined;
    case "object": return v && typeof v === "object" ? valuesFromInput(f.fields ?? [], v as Record<string, unknown>) : undefined;
    case "objectList": return Array.isArray(v)
      ? v.map((row) => valuesFromInput(f.fields ?? [], (row ?? {}) as Record<string, unknown>)) : undefined;
    case "json": return JSON.stringify(v, null, 2);
    default: return typeof v === "string" ? v : String(v);
  }
}
