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

// ---- question and hypothesis ----------------------------------------------------------------------------------------

export interface ResearchQuestion {
  question: string; clarity_assessment?: string; scope_assessment?: string; refines_draft: boolean;
}
export interface Hypothesis {
  statement: string; independent: string[]; dependent: string[]; control: string[]; direction?: string;
  null_hypothesis?: string; falsification_test?: string; flags: string[];
}

/** What each platform check on a hypothesis means (Ch.12.6 failure modes); the flags come from fixed rules. */
export const FLAG_TEXT: Record<string, string> = {
  COMPOUND: "May be compound: one prediction per outcome is easier to test.",
  NULL_NOT_DISTINCT: "The null form does not state a distinct no-effect outcome.",
  FALSIFICATION_VAGUE: "The falsification test names no concrete observation or threshold.",
  VARIABLE_OVERLAP: "A variable is listed as both independent and dependent.",
};

export function researchQuestions(p: Record<string, unknown>): ResearchQuestion[] {
  return arr(p.questions, (x) => {
    const o = obj(x);
    const question = str(o?.question);
    return question ? { question, clarity_assessment: str(o?.clarity_assessment),
      scope_assessment: str(o?.scope_assessment), refines_draft: o?.refines_draft === true } : null;
  });
}

export function hypotheses(p: Record<string, unknown>): Hypothesis[] {
  const list = (v: unknown) => arr(v, (y) => str(y) ?? null);
  return arr(p.hypotheses, (x) => {
    const o = obj(x);
    const statement = str(o?.statement);
    return statement ? { statement, independent: list(o?.independent_variables), dependent: list(o?.dependent_variables),
      control: list(o?.control_variables), direction: str(o?.direction), null_hypothesis: str(o?.null_hypothesis),
      falsification_test: str(o?.falsification_test), flags: list(o?.flags) } : null;
  });
}

// ---- methodology ----------------------------------------------------------------------------------------------------

export interface Design { approach?: string; design: string; rationale?: string; trade_offs?: string }
export interface Methodology {
  recommended?: Design; alternatives: Design[]; framework?: string; procedure: string[]; evaluation?: string;
  threats: { threat: string; mitigation?: string }[]; ethicsLikely: boolean; ethicsNotes: string[];
}

const design = (v: unknown): Design | null => {
  const o = obj(v);
  const d = str(o?.design);
  return d ? { approach: str(o?.approach), design: d, rationale: str(o?.rationale), trade_offs: str(o?.trade_offs) } : null;
};

export function methodology(p: Record<string, unknown>): Methodology {
  return {
    recommended: design(p.recommended_design) ?? undefined,
    alternatives: arr(p.alternatives, design),
    framework: str(p.framework),
    procedure: strings(p, "procedure"),
    evaluation: str(p.evaluation_strategy),
    threats: arr(p.validity_threats, (x) => {
      const o = obj(x);
      const threat = str(o?.threat);
      return threat ? { threat, mitigation: str(o?.mitigation) } : null;
    }),
    ethicsLikely: p.ethics_review_likely === true,
    ethicsNotes: strings(p, "ethics_notes"),
  };
}

// ---- dataset discovery (Ch.12.8) ---------------------------------------------------------------------------------

export interface Dataset {
  name: string; repository: string; identifier: string; url?: string; size: string; modality: string;
  licence: string; access: string; suitability?: string; unknown: string[]; constraintNotes: string[];
}

export function datasets(p: Record<string, unknown>): Dataset[] {
  return arr(p.datasets, (x) => {
    const o = obj(x);
    const name = str(o?.name);
    if (!o || !name) return null;
    return { name, repository: str(o.repository) ?? "", identifier: str(o.identifier) ?? "", url: str(o.url),
             size: str(o.size) ?? "UNKNOWN", modality: str(o.modality) ?? "UNKNOWN",
             licence: str(o.licence) ?? "UNKNOWN", access: str(o.access_conditions) ?? "UNKNOWN",
             suitability: str(o.suitability), unknown: strings(o, "unknown_fields"),
             constraintNotes: strings(o, "constraint_notes") };
  });
}

// ---- statistical analysis (Ch.12.9) -----------------------------------------------------------------------------

export interface Assumption { assumption: string; status: string; evidence?: string }
export interface ComputedResult {
  function: string; callId: string; parameters: Record<string, unknown>; result: Record<string, unknown>;
  warnings: string[];
}
export interface Statistics {
  test?: string; rationale?: string; assumptions: Assumption[]; alternatives: string[];
  results: ComputedResult[]; interpretation?: string; multipleComparisons?: string;
  chart: Record<string, unknown> | null;
}

export function statistics(p: Record<string, unknown>): Statistics {
  const rec = obj(p.test_recommendation);
  return {
    test: str(rec?.test), rationale: str(rec?.rationale),
    assumptions: arr(rec?.assumptions, (x) => {
      const o = obj(x);
      const a = str(o?.assumption);
      return a ? { assumption: a, status: str(o?.status) ?? "UNCHECKED", evidence: str(o?.evidence) } : null;
    }),
    alternatives: rec ? strings(rec, "alternatives") : [],
    results: arr(p.computed_results, (x) => {
      const o = obj(x);
      const fn = str(o?.function);
      return o && fn ? { function: fn, callId: str(o.tool_call_id) ?? "", parameters: obj(o.parameters) ?? {},
                         result: obj(o.result) ?? {}, warnings: strings(o, "warnings") } : null;
    }),
    interpretation: str(p.interpretation),
    multipleComparisons: str(p.multiple_comparisons_note),
    chart: obj(p.chart_spec) ?? null,
  };
}

// ---- academic writing (Ch.12.10) ---------------------------------------------------------------------------------

export interface CitationLink { marker: string; sourceId?: string; documentId?: string; label: string }
export interface Writing {
  text: string; disclosure?: string; changes: string[]; citations: CitationLink[]; needsSource: string[];
  references: string[]; preservation: string[];
}

export function writing(p: Record<string, unknown>): Writing {
  return {
    text: str(p.text) ?? "", disclosure: str(p.disclosure) || undefined, changes: strings(p, "change_rationale"),
    citations: arr(p.citation_map, (x) => {
      const o = obj(x);
      const marker = str(o?.marker);
      return o && marker ? { marker, sourceId: str(o.source_id), documentId: str(o.document_id),
                             label: str(o.label) ?? "" } : null;
    }),
    needsSource: strings(p, "needs_source"), references: strings(p, "references"),
    preservation: strings(p, "preservation_notes"),
  };
}

// ---- critical review (Ch.12.11) ---------------------------------------------------------------------------------

export interface ReviewIssue {
  severity: string; category: string; page?: number; section?: string; quote: string; explanation: string;
  suggestion: string; flags: string[]; evidence: EvidenceRef[];
}
export interface CitationCheckRow { reference: string; doi?: string; status: string; checkedBy: string; note?: string }
export interface Review {
  strengths: string[]; issues: ReviewIssue[]; unsupported: { quote: string; page?: number; reason: string }[];
  citations: CitationCheckRow[];
}

const num = (v: unknown) => (typeof v === "number" ? v : undefined);

export function review(p: Record<string, unknown>): Review {
  return {
    strengths: strings(p, "strengths"),
    issues: arr(p.issues, (x) => {
      const o = obj(x);
      const loc = obj(o?.location);
      const quote = str(loc?.quote);
      return o && quote ? {
        severity: str(o.severity) ?? "MINOR", category: str(o.category) ?? "OTHER", page: num(loc?.page),
        section: str(loc?.section), quote, explanation: str(o.explanation) ?? "", suggestion: str(o.suggestion) ?? "",
        flags: strings(o, "flags"), evidence: evidenceRefs(o.evidence),
      } : null;
    }),
    unsupported: arr(p.unsupported_claims, (x) => {
      const o = obj(x);
      const quote = str(o?.quote);
      return o && quote ? { quote, page: num(o.page), reason: str(o.reason) ?? "" } : null;
    }),
    citations: arr(p.citation_checks, (x) => {
      const o = obj(x);
      const reference = str(o?.reference);
      return o && reference ? { reference, doi: str(o.doi), status: str(o.status) ?? "UNVERIFIED",
                                checkedBy: str(o.checked_by) ?? "NOT_CHECKED", note: str(o.note) } : null;
    }),
  };
}

/** Output formats this viewer has a dedicated view for; anything else falls back to the stored Markdown. */
export const KNOWN_SCHEMAS = new Set(["literature-review/1", "research-gap/1", "research-discovery/1",
                                      "question-hypothesis/1", "methodology/1", "dataset-discovery/1",
                                      "statistical-analysis/1", "academic-writing/1", "critical-reviewer/1"]);
