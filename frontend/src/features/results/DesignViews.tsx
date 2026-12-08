import { Alert } from "@/components/ui/Alert";
import { ClaimTypeBadge } from "@/lib/trust/claims";
import { FLAG_TEXT, hypotheses, methodology, researchQuestions } from "./payload";

const DIRECTION: Record<string, string> = {
  POSITIVE: "Positive", NEGATIVE: "Negative", DIFFERENCE: "A difference", NON_DIRECTIONAL: "Non-directional",
};

const APPROACH: Record<string, string> = { QUALITATIVE: "Qualitative", QUANTITATIVE: "Quantitative", MIXED: "Mixed methods" };

const list = (items: string[]) => (items.length ? items.join(", ") : "none given");

/** Ch.12.6: questions with clarity and scope, objectives, and hypotheses with variables, null form and test. */
export function QuestionsAndHypotheses({ raw }: { raw: Record<string, unknown> }) {
  const questions = researchQuestions(raw);
  const hyps = hypotheses(raw);
  const objectives = Array.isArray(raw.objectives) ? raw.objectives.filter((o): o is string => typeof o === "string") : [];
  const assumptions = Array.isArray(raw.assumptions) ? raw.assumptions.filter((o): o is string => typeof o === "string") : [];
  return (
    <>
      <section aria-labelledby="questions-h">
        <h2 id="questions-h" className="mb-2 text-lg font-semibold">Research questions</h2>
        <ul className="space-y-2">
          {questions.map((q, i) => (
            <li key={i} className="rounded-md border border-slate-200 bg-white p-3 text-sm">
              <p className="font-medium text-slate-900">{q.question}</p>
              {q.refines_draft && <p className="text-xs text-slate-600">Refines your draft question.</p>}
              <dl className="mt-1 grid grid-cols-[auto_1fr] gap-x-3 text-xs text-slate-700">
                {q.clarity_assessment && <><dt className="font-medium">Clarity</dt><dd>{q.clarity_assessment}</dd></>}
                {q.scope_assessment && <><dt className="font-medium">Scope</dt><dd>{q.scope_assessment}</dd></>}
              </dl>
            </li>
          ))}
        </ul>
      </section>
      {objectives.length > 0 && (
        <section aria-labelledby="objectives-h">
          <h2 id="objectives-h" className="mb-2 text-lg font-semibold">Objectives</h2>
          <ul className="list-disc space-y-1 pl-5 text-sm">{objectives.map((o) => <li key={o}>{o}</li>)}</ul>
        </section>
      )}
      <section aria-labelledby="hypotheses-h">
        <h2 id="hypotheses-h" className="mb-2 text-lg font-semibold">Hypotheses</h2>
        <p className="mb-2 text-xs text-slate-600">
          Hypotheses are proposals to be tested. They are kept as hypotheses and never become supported findings.
        </p>
        <ol className="space-y-3">
          {hyps.map((h, i) => (
            <li key={i} className={`rounded-md border p-3 text-sm ${h.flags.length ? "border-amber-400" : "border-slate-200"} bg-white`}>
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-semibold">H{i + 1}</span><ClaimTypeBadge type="HYPOTHESIS" />
              </div>
              <p className="mt-1 text-slate-900">{h.statement}</p>
              <dl className="mt-2 grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-xs text-slate-700">
                <dt className="font-medium">Independent</dt><dd>{list(h.independent)}</dd>
                <dt className="font-medium">Dependent</dt><dd>{list(h.dependent)}</dd>
                <dt className="font-medium">Controls</dt><dd>{list(h.control)}</dd>
                {h.direction && <><dt className="font-medium">Direction</dt><dd>{DIRECTION[h.direction] ?? h.direction}</dd></>}
                {h.null_hypothesis && <><dt className="font-medium">Null form</dt><dd>{h.null_hypothesis}</dd></>}
                {h.falsification_test && <><dt className="font-medium">Falsified if</dt><dd>{h.falsification_test}</dd></>}
              </dl>
              {h.flags.length > 0 && (
                <div className="mt-2 rounded border border-amber-300 bg-amber-50 p-2 text-xs text-amber-950">
                  <p className="font-medium"><span aria-hidden>⚠ </span>Platform checks</p>
                  <ul className="list-disc pl-5">{h.flags.map((f) => <li key={f}>{FLAG_TEXT[f] ?? f}</li>)}</ul>
                </div>
              )}
            </li>
          ))}
        </ol>
      </section>
      {assumptions.length > 0 && (
        <section aria-labelledby="assumptions-h">
          <h2 id="assumptions-h" className="mb-2 text-lg font-semibold">Assumptions</h2>
          <ul className="list-disc space-y-1 pl-5 text-sm">{assumptions.map((a) => <li key={a}>{a}</li>)}</ul>
        </section>
      )}
    </>
  );
}

/** Ch.12.7: the recommended design, at least one alternative with trade-offs, procedure, evaluation, threats, ethics. */
export function MethodologyView({ raw }: { raw: Record<string, unknown> }) {
  const m = methodology(raw);
  return (
    <>
      {m.ethicsLikely && (
        <Alert tone="warning" title="Ethics approval is likely to be needed">
          <ul className="list-disc pl-5">{m.ethicsNotes.map((n) => <li key={n}>{n}</li>)}</ul>
        </Alert>
      )}
      {m.recommended && (
        <section aria-labelledby="design-h">
          <h2 id="design-h" className="mb-2 text-lg font-semibold">Recommended design</h2>
          <div className="rounded-md border border-slate-200 bg-white p-3 text-sm">
            <p className="text-xs font-medium text-slate-600">{APPROACH[m.recommended.approach ?? ""] ?? m.recommended.approach}</p>
            <p className="font-medium text-slate-900">{m.recommended.design}</p>
            {m.recommended.rationale && <p className="mt-1 text-slate-700">{m.recommended.rationale}</p>}
          </div>
        </section>
      )}
      <section aria-labelledby="alternatives-h">
        <h2 id="alternatives-h" className="mb-2 text-lg font-semibold">Alternatives</h2>
        <ul className="space-y-2">
          {m.alternatives.map((a, i) => (
            <li key={i} className="rounded-md border border-slate-200 bg-white p-3 text-sm">
              <p className="text-xs font-medium text-slate-600">{APPROACH[a.approach ?? ""] ?? a.approach}</p>
              <p className="font-medium text-slate-900">{a.design}</p>
              {a.trade_offs && <p className="mt-1 text-slate-700"><span className="font-medium">Trade-offs:</span> {a.trade_offs}</p>}
            </li>
          ))}
        </ul>
      </section>
      {(m.framework || m.procedure.length > 0 || m.evaluation) && (
        <section aria-labelledby="procedure-h">
          <h2 id="procedure-h" className="mb-2 text-lg font-semibold">Framework and procedure</h2>
          {m.framework && <p className="mb-2 text-sm">{m.framework}</p>}
          {m.procedure.length > 0 && <ol className="list-decimal space-y-1 pl-5 text-sm">{m.procedure.map((s, i) => <li key={i}>{s}</li>)}</ol>}
          {m.evaluation && <p className="mt-2 text-sm"><span className="font-medium">Evaluation:</span> {m.evaluation}</p>}
        </section>
      )}
      <section aria-labelledby="threats-h">
        <h2 id="threats-h" className="mb-2 text-lg font-semibold">Threats to validity</h2>
        {m.threats.length === 0 ? <p className="text-sm text-slate-600">None identified.</p> : (
          <table className="w-full text-left text-sm">
            <thead><tr className="border-b border-slate-200 text-xs text-slate-600"><th className="py-1 pr-3">Threat</th><th className="py-1">Mitigation</th></tr></thead>
            <tbody>{m.threats.map((t, i) => (
              <tr key={i} className="border-b border-slate-100 align-top"><td className="py-1 pr-3">{t.threat}</td><td className="py-1">{t.mitigation ?? "–"}</td></tr>
            ))}</tbody>
          </table>
        )}
      </section>
      {!m.ethicsLikely && m.ethicsNotes.length > 0 && (
        <section aria-labelledby="ethics-h">
          <h2 id="ethics-h" className="mb-2 text-lg font-semibold">Ethics</h2>
          <ul className="list-disc space-y-1 pl-5 text-sm">{m.ethicsNotes.map((n) => <li key={n}>{n}</li>)}</ul>
        </section>
      )}
    </>
  );
}
