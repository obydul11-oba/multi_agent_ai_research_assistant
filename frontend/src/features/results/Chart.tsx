/**
 * Draws the platform's Vega-Lite subset (D88): bar, line, point or boxplot of x and y, with an optional colour
 * channel, from the data the data_visualization tool inlined. No Vega runtime and no remote data: the spec was
 * validated by the platform and its values are the tool's numbers. A table of the same values is always offered.
 *
 * Colours: the validated reference palette, in fixed order (dataviz skill references/palette.md, light surface);
 * identity never rests on colour alone (legend plus a native tooltip on every mark).
 */
import { useId } from "react";

const SERIES = ["#257de0", "#f47230", "#00b894", "#f2a600", "#ee7fac", "#008a17", "#6a4ce2", "#ec4647"];
const INK = "#191919";
const INK_2 = "#666666";
const GRID = "#e5e7eb";
const W = 640, H = 320, M = { top: 16, right: 16, bottom: 56, left: 64 };

interface Channel { field?: string; type?: string; title?: string }
type Row = Record<string, unknown>;

export interface ChartSpec {
  title?: string;
  mark: string;
  encoding: { x: Channel; y: Channel; color?: Channel };
  values: Row[];
}

/** The renderable part of a chart_spec, or null when it is not the platform subset. */
export function readChart(spec: Record<string, unknown> | null): ChartSpec | null {
  if (!spec) return null;
  const mark = typeof spec.mark === "string" ? spec.mark : (spec.mark as { type?: string } | undefined)?.type;
  const enc = spec.encoding as ChartSpec["encoding"] | undefined;
  const values = (spec.data as { values?: unknown } | undefined)?.values;
  if (!mark || !["bar", "line", "point", "boxplot"].includes(mark) || !enc?.x?.field || !enc?.y?.field
      || !Array.isArray(values)) return null;
  return { title: typeof spec.title === "string" ? spec.title : undefined, mark, encoding: enc,
           values: values.filter((v): v is Row => !!v && typeof v === "object") };
}

const label = (c: Channel) => c.title ?? c.field ?? "";
const fmt = (v: unknown) => (typeof v === "number" ? Number(v.toPrecision(6)).toString() : String(v ?? "–"));

function ticks(lo: number, hi: number, n = 5): number[] {
  if (lo === hi) return [lo];
  const step0 = (hi - lo) / n;
  const mag = 10 ** Math.floor(Math.log10(step0));
  const step = [1, 2, 5, 10].map((m) => m * mag).find((s) => s >= step0) ?? step0;
  const out = [];
  for (let t = Math.ceil(lo / step) * step; t <= hi + step * 1e-9; t += step) out.push(Number(t.toPrecision(12)));
  return out;
}

function quartiles(xs: number[]) {
  const s = [...xs].sort((a, b) => a - b);
  const q = (p: number) => {
    const i = (s.length - 1) * p, lo = Math.floor(i), hi = Math.ceil(i);
    return s[lo] + (s[hi] - s[lo]) * (i - lo);
  };
  return { min: s[0], q1: q(0.25), med: q(0.5), q3: q(0.75), max: s[s.length - 1] };
}

export function Chart({ spec }: { spec: ChartSpec }) {
  const titleId = useId();
  const { x, y, color } = spec.encoding;
  const xf = x.field!, yf = y.field!, cf = color?.field;
  const rows = spec.values.filter((r) => typeof r[yf] === "number" || spec.mark === "boxplot");
  const series = cf ? [...new Set(rows.map((r) => String(r[cf])))] : [""];
  const colourOf = (r: Row) => SERIES[(cf ? series.indexOf(String(r[cf])) : 0) % SERIES.length];
  const quantX = x.type === "quantitative";
  const cats = quantX ? [] : [...new Set(rows.map((r) => String(r[xf])))];
  const ys = rows.map((r) => Number(r[yf])).filter(Number.isFinite);
  const xs = quantX ? rows.map((r) => Number(r[xf])).filter(Number.isFinite) : [];
  if (ys.length === 0) return <p className="text-sm text-slate-600">The chart has no values to draw.</p>;

  const yLo = spec.mark === "bar" ? Math.min(0, ...ys) : Math.min(...ys);
  const yHi = spec.mark === "bar" ? Math.max(0, ...ys) : Math.max(...ys);
  const pad = spec.mark === "bar" ? 0 : (yHi - yLo || 1) * 0.05;
  const yTicks = ticks(yLo - pad, yHi + pad);
  const y0 = Math.min(yTicks[0], yLo - pad), y1 = Math.max(yTicks[yTicks.length - 1], yHi + pad);
  const iw = W - M.left - M.right, ih = H - M.top - M.bottom;
  const sy = (v: number) => M.top + ih - ((v - y0) / (y1 - y0 || 1)) * ih;
  const band = cats.length ? iw / cats.length : 0;
  const xLo = Math.min(...xs), xHi = Math.max(...xs);
  const sx = (r: Row) => quantX ? M.left + ((Number(r[xf]) - xLo) / (xHi - xLo || 1)) * iw
    : M.left + band * (cats.indexOf(String(r[xf])) + 0.5);
  const tip = (r: Row) => `${label(x)}: ${fmt(r[xf])}, ${label(y)}: ${fmt(r[yf])}${cf ? `, ${label(color!)}: ${fmt(r[cf])}` : ""}`;

  const marks: React.ReactNode[] = [];
  if (spec.mark === "bar") {
    const inner = Math.min(48, band * 0.7);
    const w = (inner - 2 * (series.length - 1)) / series.length;
    rows.forEach((r, i) => {
      const k = cf ? series.indexOf(String(r[cf])) : 0;
      const left = sx(r) - inner / 2 + k * (w + 2);
      const v = Number(r[yf]), top = sy(Math.max(v, 0)), bottom = sy(Math.min(v, 0));
      const h = Math.max(1, bottom - top), rad = Math.min(4, w / 2, h);
      // Rounded at the data end only, square on the baseline.
      const d = v >= 0
        ? `M${left},${bottom}V${top + rad}Q${left},${top} ${left + rad},${top}H${left + w - rad}Q${left + w},${top} ${left + w},${top + rad}V${bottom}Z`
        : `M${left},${top}V${bottom - rad}Q${left},${bottom} ${left + rad},${bottom}H${left + w - rad}Q${left + w},${bottom} ${left + w},${bottom - rad}V${top}Z`;
      marks.push(<path key={i} d={d} fill={colourOf(r)}><title>{tip(r)}</title></path>);
    });
  } else if (spec.mark === "boxplot") {
    cats.forEach((c, i) => {
      const vals = rows.filter((r) => String(r[xf]) === c).map((r) => Number(r[yf])).filter(Number.isFinite);
      if (!vals.length) return;
      const q = quartiles(vals), cx = M.left + band * (i + 0.5), w = Math.min(40, band * 0.5);
      marks.push(
        <g key={c} stroke={INK} strokeWidth={1.5}>
          <title>{`${c}: median ${fmt(q.med)}, quartiles ${fmt(q.q1)}–${fmt(q.q3)}, range ${fmt(q.min)}–${fmt(q.max)} (n = ${vals.length})`}</title>
          <line x1={cx} x2={cx} y1={sy(q.min)} y2={sy(q.q1)} /><line x1={cx} x2={cx} y1={sy(q.q3)} y2={sy(q.max)} />
          <rect x={cx - w / 2} y={sy(q.q3)} width={w} height={Math.max(1, sy(q.q1) - sy(q.q3))} rx={4}
                fill={SERIES[0]} fillOpacity={0.35} stroke={SERIES[0]} strokeWidth={2} />
          <line x1={cx - w / 2} x2={cx + w / 2} y1={sy(q.med)} y2={sy(q.med)} strokeWidth={2} />
        </g>);
    });
  } else {
    if (spec.mark === "line") {
      series.forEach((s, k) => {
        const pts = rows.filter((r) => !cf || String(r[cf]) === s)
          .sort((a, b) => (quantX ? Number(a[xf]) - Number(b[xf]) : cats.indexOf(String(a[xf])) - cats.indexOf(String(b[xf]))));
        marks.push(<polyline key={`l${k}`} points={pts.map((r) => `${sx(r)},${sy(Number(r[yf]))}`).join(" ")}
                             fill="none" stroke={SERIES[k % SERIES.length]} strokeWidth={2} />);
      });
    }
    rows.forEach((r, i) => marks.push(
      <circle key={i} cx={sx(r)} cy={sy(Number(r[yf]))} r={4} fill={colourOf(r)} stroke="#ffffff" strokeWidth={2}>
        <title>{tip(r)}</title>
      </circle>));
  }

  return (
    <figure className="space-y-2">
      {spec.title && <figcaption id={titleId} className="text-sm font-medium text-slate-900">{spec.title}</figcaption>}
      {cf && series.length > 1 && (
        <ul className="flex flex-wrap gap-3 text-xs text-slate-800" aria-label="Legend">
          {series.map((s, k) => (
            <li key={s} className="flex items-center gap-1">
              <span aria-hidden className="inline-block size-3 rounded-sm" style={{ background: SERIES[k % SERIES.length] }} />{s}
            </li>
          ))}
        </ul>
      )}
      <svg viewBox={`0 0 ${W} ${H}`} className="w-full max-w-2xl" role="img"
           aria-label={`${spec.title ?? "Chart"}: ${label(y)} by ${label(x)}. The values are in the table below.`}>
        {yTicks.map((t) => (
          <g key={t}>
            <line x1={M.left} x2={W - M.right} y1={sy(t)} y2={sy(t)} stroke={GRID} />
            <text x={M.left - 8} y={sy(t)} dy="0.32em" textAnchor="end" fontSize={11} fill={INK_2}>{fmt(t)}</text>
          </g>
        ))}
        {(quantX ? ticks(xLo, xHi) : cats).map((c) => {
          const px = quantX ? M.left + ((Number(c) - xLo) / (xHi - xLo || 1)) * iw : M.left + band * (cats.indexOf(String(c)) + 0.5);
          return <text key={String(c)} x={px} y={H - M.bottom + 16} textAnchor="middle" fontSize={11} fill={INK_2}>
            {String(c).length > 14 ? `${String(c).slice(0, 13)}…` : fmt(c)}</text>;
        })}
        <line x1={M.left} x2={W - M.right} y1={sy(Math.max(y0, Math.min(0, y1)))} y2={sy(Math.max(y0, Math.min(0, y1)))} stroke={INK_2} />
        {marks}
        <text x={M.left + iw / 2} y={H - 12} textAnchor="middle" fontSize={12} fill={INK}>{label(x)}</text>
        <text transform={`translate(14 ${M.top + ih / 2}) rotate(-90)`} textAnchor="middle" fontSize={12} fill={INK}>{label(y)}</text>
      </svg>
      <details className="text-sm">
        <summary className="cursor-pointer text-slate-800">Show the values as a table</summary>
        <table className="mt-2 text-left text-xs">
          <thead><tr className="border-b border-slate-200 text-slate-600">
            {[x, y, ...(color ? [color] : [])].map((c) => <th key={c.field} scope="col" className="py-1 pr-4">{label(c)}</th>)}
          </tr></thead>
          <tbody>{spec.values.slice(0, 500).map((r, i) => (
            <tr key={i} className="border-b border-slate-100">
              {[xf, yf, ...(cf ? [cf] : [])].map((f) => <td key={f} className="py-0.5 pr-4">{fmt(r[f])}</td>)}
            </tr>
          ))}</tbody>
        </table>
        {spec.values.length > 500 && <p className="text-xs text-slate-600">First 500 of {spec.values.length} rows.</p>}
      </details>
    </figure>
  );
}
