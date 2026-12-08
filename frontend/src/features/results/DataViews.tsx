import { Alert } from "@/components/ui/Alert";
import { Chart, readChart } from "./Chart";
import { datasets, statistics } from "./payload";

const STATUS: Record<string, string> = {
  MET: "Met", VIOLATED: "Violated", UNCHECKED: "Not checked", NOT_APPLICABLE: "Not applicable",
};
const FUNCTION: Record<string, string> = {
  descriptive: "Descriptive statistics", shapiro_wilk: "Shapiro-Wilk normality test", levene: "Levene's test",
  t_test_independent: "Independent t-test", welch_t_test: "Welch's t-test", t_test_paired: "Paired t-test",
  mann_whitney_u: "Mann-Whitney U test", wilcoxon_signed_rank: "Wilcoxon signed-rank test",
  one_way_anova: "One-way ANOVA", kruskal_wallis: "Kruskal-Wallis test",
  chi_square_independence: "Chi-square test of independence", fisher_exact: "Fisher's exact test",
  pearson_correlation: "Pearson correlation", spearman_correlation: "Spearman correlation",
  linear_regression: "Linear regression", logistic_regression: "Logistic regression",
  power_t_test: "Power of a t-test", sample_size_t_test: "Sample size for a t-test",
  multiple_comparison_correction: "Multiple-comparison correction",
};

const unknown = (v: string) => (v === "UNKNOWN" ? <span className="text-amber-900">Unknown</span> : v);

/** Ch.12.8: candidate datasets with what each repository record states; unknown fields are shown as such. */
export function DatasetsView({ raw }: { raw: Record<string, unknown> }) {
  const items = datasets(raw);
  const comparison = typeof raw.comparison === "string" ? raw.comparison : undefined;
  return (
    <>
      <section aria-labelledby="datasets-h">
        <h2 id="datasets-h" className="mb-1 text-lg font-semibold">Datasets</h2>
        <p className="mb-2 text-xs text-slate-600">
          Licence, access, size and modality are copied from the repository records, not interpreted. This is not
          legal advice: check the terms on the repository before using a dataset.
        </p>
        {items.length === 0 ? <p className="text-sm text-slate-600">No dataset matched the request.</p> : (
          <ul className="space-y-3">
            {items.map((d) => (
              <li key={`${d.repository}:${d.identifier}`} className="rounded-md border border-slate-200 bg-white p-3 text-sm">
                <p className="font-medium text-slate-900">
                  {d.url ? <a className="text-indigo-800 underline" href={d.url} target="_blank" rel="noreferrer noopener">{d.name}</a> : d.name}
                </p>
                <p className="text-xs text-slate-600">{d.repository} · {d.identifier}</p>
                <dl className="mt-2 grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-xs text-slate-700">
                  <dt className="font-medium">Licence</dt><dd>{unknown(d.licence)}</dd>
                  <dt className="font-medium">Access</dt><dd>{unknown(d.access)}</dd>
                  <dt className="font-medium">Size</dt><dd>{unknown(d.size)}</dd>
                  <dt className="font-medium">Modality</dt><dd>{unknown(d.modality)}</dd>
                </dl>
                {d.suitability && <p className="mt-2 text-slate-800"><span className="font-medium">Suitability:</span> {d.suitability}</p>}
                {d.constraintNotes.length > 0 && (
                  <div className="mt-2 rounded border border-amber-300 bg-amber-50 p-2 text-xs text-amber-950">
                    <p className="font-medium"><span aria-hidden>⚠ </span>Check against your constraints</p>
                    <ul className="list-disc pl-5">{d.constraintNotes.map((n) => <li key={n}>{n}</li>)}</ul>
                  </div>
                )}
              </li>
            ))}
          </ul>
        )}
      </section>
      {comparison && (
        <section aria-labelledby="comparison-h">
          <h2 id="comparison-h" className="mb-2 text-lg font-semibold">Comparison</h2>
          <p className="text-sm">{comparison}</p>
        </section>
      )}
    </>
  );
}

/** Ch.12.9: the recommended test, assumption checks, tool-computed results, interpretation and the chart. */
export function StatisticsView({ raw }: { raw: Record<string, unknown> }) {
  const s = statistics(raw);
  const chart = readChart(s.chart);
  return (
    <>
      <section aria-labelledby="test-h">
        <h2 id="test-h" className="mb-2 text-lg font-semibold">Recommended test</h2>
        <div className="rounded-md border border-slate-200 bg-white p-3 text-sm">
          <p className="font-medium text-slate-900">{s.test ?? "–"}</p>
          {s.rationale && <p className="mt-1 text-slate-700">{s.rationale}</p>}
          {s.alternatives.length > 0 && <p className="mt-1 text-xs text-slate-600">Alternatives: {s.alternatives.join(", ")}</p>}
        </div>
        {s.assumptions.length > 0 && (
          <table className="mt-3 w-full text-left text-sm">
            <caption className="sr-only">Assumption checks</caption>
            <thead><tr className="border-b border-slate-200 text-xs text-slate-600">
              <th scope="col" className="py-1 pr-3">Assumption</th><th scope="col" className="py-1 pr-3">Status</th>
              <th scope="col" className="py-1">Checked by</th>
            </tr></thead>
            <tbody>{s.assumptions.map((a) => (
              <tr key={a.assumption} className="border-b border-slate-100 align-top">
                <td className="py-1 pr-3">{a.assumption}</td>
                <td className={`py-1 pr-3 ${a.status === "VIOLATED" ? "font-medium text-red-800" : a.status === "UNCHECKED" ? "text-amber-900" : ""}`}>
                  {STATUS[a.status] ?? a.status}</td>
                <td className="py-1 font-mono text-xs">{a.evidence ?? "–"}</td>
              </tr>
            ))}</tbody>
          </table>
        )}
      </section>
      {s.multipleComparisons && <Alert tone="warning" title="Multiple comparisons">{s.multipleComparisons}</Alert>}
      {s.interpretation && (
        <section aria-labelledby="interpretation-h">
          <h2 id="interpretation-h" className="mb-2 text-lg font-semibold">Interpretation</h2>
          <p className="text-sm">{s.interpretation}</p>
        </section>
      )}
      {chart && (
        <section aria-labelledby="chart-h">
          <h2 id="chart-h" className="mb-2 text-lg font-semibold">Chart</h2>
          <Chart spec={chart} />
        </section>
      )}
      <section aria-labelledby="computed-h">
        <h2 id="computed-h" className="mb-1 text-lg font-semibold">Computed results</h2>
        <p className="mb-2 text-xs text-slate-600">
          Every number here was computed by the platform&apos;s statistics tool, not written by the model.
        </p>
        {s.results.length === 0 ? <p className="text-sm text-slate-600">Nothing was computed in this run.</p> : (
          <ul className="space-y-2">
            {s.results.map((r) => (
              <li key={r.callId} className="rounded-md border border-slate-200 bg-white p-3 text-sm">
                <details>
                  <summary className="cursor-pointer">
                    <span className="font-medium">{FUNCTION[r.function] ?? r.function}</span>
                    <span className="ml-2 font-mono text-xs text-slate-600">{r.callId}</span>
                  </summary>
                  <ResultTable result={r.result} />
                </details>
                {r.warnings.length > 0 && (
                  <ul className="mt-1 list-disc pl-5 text-xs text-amber-900">{r.warnings.map((w) => <li key={w}>{w}</li>)}</ul>
                )}
              </li>
            ))}
          </ul>
        )}
      </section>
    </>
  );
}

/** A result as a table: scalars as rows; lists of records (groups, coefficients) as nested tables. */
function ResultTable({ result }: { result: Record<string, unknown> }) {
  const scalars = Object.entries(result).filter(([, v]) => v === null || typeof v !== "object");
  const nested = Object.entries(result).filter(([, v]) => v !== null && typeof v === "object");
  return (
    <div className="mt-2 space-y-2 text-xs">
      {scalars.length > 0 && (
        <table className="text-left"><tbody>{scalars.map(([k, v]) => (
          <tr key={k}><th scope="row" className="pr-4 font-medium text-slate-700">{k.replace(/_/g, " ")}</th>
            <td className="font-mono">{v === null ? "–" : String(v)}</td></tr>
        ))}</tbody></table>
      )}
      {nested.map(([k, v]) => {
        const rows = Array.isArray(v) ? v.filter((x) => x && typeof x === "object") as Record<string, unknown>[] : [];
        const cols = [...new Set(rows.flatMap((r) => Object.keys(r).filter((c) => typeof r[c] !== "object" || r[c] === null)))];
        return (
          <div key={k}>
            <p className="font-medium text-slate-700">{k.replace(/_/g, " ")}</p>
            {rows.length > 0 ? (
              <table className="text-left">
                <thead><tr>{cols.map((c) => <th key={c} scope="col" className="pr-3 font-medium text-slate-600">{c.replace(/_/g, " ")}</th>)}</tr></thead>
                <tbody>{rows.map((r, i) => (
                  <tr key={i}>{cols.map((c) => <td key={c} className="pr-3 font-mono">{r[c] === null || r[c] === undefined ? "–" : String(r[c])}</td>)}</tr>
                ))}</tbody>
              </table>
            ) : <pre className="whitespace-pre-wrap font-mono">{JSON.stringify(v)}</pre>}
          </div>
        );
      })}
    </div>
  );
}
