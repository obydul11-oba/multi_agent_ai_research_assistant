/** Typed views of agent outputs (contracts/agents/<id>/1/output.schema.json); everything is optional and checked. */

export interface EvidenceRef { chunk_id: string; quote?: string }
export interface Claim { statement: string; finding_type: string; evidence: EvidenceRef[] }

export interface Payload {
  summary?: string;
  claims: Claim[];
  limitations: string[];
  handoffs: { needed_capability?: string; reason?: string }[];
  raw: Record<string, unknown>;
}

const arr = <T,>(v: unknown, f: (x: unknown) => T | null): T[] =>
  Array.isArray(v) ? v.map(f).filter((x): x is T => x !== null) : [];
const str = (v: unknown) => (typeof v === "string" ? v : undefined);
const obj = (v: unknown) => (v && typeof v === "object" && !Array.isArray(v) ? (v as Record<string, unknown>) : null);

export function evidenceRefs(v: unknown): EvidenceRef[] {
  return arr(v, (x) => {
    const o = obj(x);
    const id = str(o?.chunk_id);
    return id ? { chunk_id: id, quote: str(o?.quote) } : null;
  });
}

export function chunkIds(v: unknown): EvidenceRef[] {
  return arr(v, (x) => (typeof x === "string" ? { chunk_id: x } : null));
}

export function readPayload(payload: unknown): Payload {
  const p = obj(payload) ?? {};
  return {
    summary: str(p.summary),
    claims: arr(p.claims, (x) => {
      const o = obj(x);
      const statement = str(o?.statement);
      return statement ? { statement, finding_type: str(o?.finding_type) ?? "UNVERIFIED", evidence: evidenceRefs(o?.evidence) } : null;
    }),
    limitations: arr(p.limitations, (x) => str(x) ?? null),
    handoffs: arr(p.handoffs, (x) => {
      const o = obj(x);
      return o ? { needed_capability: str(o.needed_capability), reason: str(o.reason) } : null;
    }),
    raw: p,
  };
}

// ---- literature review ----------------------------------------------------------------------------------------------

export interface MatrixRow { document_id: string; cells: { dimension: string; value: string; refs: EvidenceRef[] }[] }

export function matrix(p: Record<string, unknown>): MatrixRow[] {
  return arr(p.matrix, (x) => {
    const o = obj(x);
    const id = str(o?.document_id);
    if (!id) return null;
    return { document_id: id, cells: arr(o?.cells, (c) => {
      const co = obj(c);
      const dimension = str(co?.dimension);
      return dimension ? { dimension, value: str(co?.value) ?? "", refs: chunkIds(co?.chunk_ids) } : null;
    }) };
  });
}

export function paperSummaries(p: Record<string, unknown>) {
  return arr(p.paper_summaries, (x) => {
    const o = obj(x);
    const id = str(o?.document_id);
    return id ? { document_id: id, summary: str(o?.summary) ?? "", refs: chunkIds(o?.chunk_ids) } : null;
  });
}

export function disagreements(p: Record<string, unknown>) {
  return arr(p.disagreements, (x) => {
    const o = obj(x);
    const topic = str(o?.topic);
    return topic ? { topic, positions: arr(o?.positions, (y) => str(y) ?? null), refs: chunkIds(o?.chunk_ids) } : null;
  });
}

export const strings = (p: Record<string, unknown>, key: string) => arr(p[key], (x) => str(x) ?? null);

// ---- research gap ---------------------------------------------------------------------------------------------------

export interface Gap {
  title: string; gap_type?: string; label?: string; description?: string; coverage?: string;
  suggested_direction?: string; supporting: EvidenceRef[]; counter: EvidenceRef[];
}

export function gaps(p: Record<string, unknown>): Gap[] {
  return arr(p.gaps, (x) => {
    const o = obj(x);
    const title = str(o?.title);
    return title ? { title, gap_type: str(o?.gap_type), label: str(o?.label), description: str(o?.description),
      coverage: str(o?.coverage), suggested_direction: str(o?.suggested_direction),
      supporting: evidenceRefs(o?.supporting), counter: evidenceRefs(o?.counter_evidence) } : null;
  });
}

// ---- research discovery ---------------------------------------------------------------------------------------------

export interface Candidate {
  title: string; authors: string[]; year?: number; venue?: string; doi?: string; url?: string;
  access_status?: string; relevance_reason?: string; provider?: string;
}

export function candidates(p: Record<string, unknown>): Candidate[] {
  return arr(p.candidates, (x) => {
    const o = obj(x);
    const title = str(o?.title);
    return title ? { title, authors: arr(o?.authors, (a) => str(a) ?? null),
      year: typeof o?.year === "number" ? o.year : undefined, venue: str(o?.venue), doi: str(o?.doi),
      url: str(o?.url), access_status: str(o?.access_status), relevance_reason: str(o?.relevance_reason),
      provider: str(o?.provider) } : null;
  });
}

export function searchLog(p: Record<string, unknown>) {
  return arr(p.search_log, (x) => {
    const o = obj(x);
    return o ? { provider: str(o.provider) ?? "", query: str(o.query) ?? "", searched_at: str(o.searched_at),
      result_count: typeof o.result_count === "number" ? o.result_count : undefined } : null;
  });
}

/** Output formats this viewer has a dedicated view for; anything else falls back to the stored Markdown. */
export const KNOWN_SCHEMAS = new Set(["literature-review/1", "research-gap/1", "research-discovery/1"]);
