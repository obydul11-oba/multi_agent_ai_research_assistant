import { Fragment, useState } from "react";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { review, writing } from "./payload";

const NEEDS_SOURCE = "[needs source]";
const TOKEN = /(\[needs source\]|\[[SD]\d{1,3}\])/g;

/** The text with its citation keys and [needs source] marks made visible; nothing is rendered as HTML. */
function MarkedText({ text, labels }: { text: string; labels: Map<string, string> }) {
  return (
    <div className="space-y-3 rounded-md border border-slate-200 bg-white p-4 text-sm leading-relaxed">
      {text.split(/\n{2,}|\n/).filter((p) => p.trim()).map((para, i) => (
        <p key={i}>
          {para.split(TOKEN).map((part, j) => {
            if (part === NEEDS_SOURCE) {
              return <mark key={j} className="rounded bg-amber-100 px-1 font-medium text-amber-950">{part}</mark>;
            }
            if (labels.has(part)) {
              return <abbr key={j} title={labels.get(part)} className="font-mono text-xs text-indigo-800 no-underline">{part}</abbr>;
            }
            return <Fragment key={j}>{part}</Fragment>;
          })}
        </p>
      ))}
    </div>
  );
}

/** Ch.12.10: revised or drafted text, the disclosure duty, changes, citation keys, what needs a source. */
export function WritingView({ raw }: { raw: Record<string, unknown> }) {
  const w = writing(raw);
  const [copied, setCopied] = useState(false);
  const labels = new Map(w.citations.map((c) => [c.marker, c.label]));
  const copy = () => void navigator.clipboard?.writeText(w.text).then(() => setCopied(true), () => setCopied(false));
  return (
    <>
      <Alert tone="warning" title="You are the author">
        {w.disclosure ?? "AI-assisted text: you are responsible for checking it and for disclosing AI assistance as "
          + "your institution's AI-use policy requires."}
      </Alert>
      <section aria-labelledby="text-h">
        <div className="mb-2 flex items-center gap-3">
          <h2 id="text-h" className="text-lg font-semibold">Text</h2>
          <Button variant="ghost" onClick={copy}>{copied ? "Copied" : "Copy text"}</Button>
        </div>
        <p className="mb-2 text-xs text-slate-600">
          Citations use keys for the project&apos;s sources (listed below). Sentences marked
          <mark className="mx-1 rounded bg-amber-100 px-1 text-amber-950">{NEEDS_SOURCE}</mark>
          need evidence before you use them.
        </p>
        <MarkedText text={w.text} labels={labels} />
      </section>
      {w.preservation.length > 0 && (
        <Alert tone="warning" title="Check the meaning">
          <ul className="list-disc pl-5">{w.preservation.map((n) => <li key={n}>{n}</li>)}</ul>
        </Alert>
      )}
      {w.needsSource.length > 0 && (
        <section aria-labelledby="needs-h">
          <h2 id="needs-h" className="mb-2 text-lg font-semibold">Needs a source ({w.needsSource.length})</h2>
          <ul className="list-disc space-y-1 pl-5 text-sm">{w.needsSource.map((s, i) => <li key={i}>{s}</li>)}</ul>
        </section>
      )}
      {w.changes.length > 0 && (
        <section aria-labelledby="changes-h">
          <h2 id="changes-h" className="mb-2 text-lg font-semibold">What changed and why</h2>
          <ul className="list-disc space-y-1 pl-5 text-sm">{w.changes.map((c, i) => <li key={i}>{c}</li>)}</ul>
        </section>
      )}
      <section aria-labelledby="cites-h">
        <h2 id="cites-h" className="mb-2 text-lg font-semibold">Citations</h2>
        {w.citations.length === 0 ? <p className="text-sm text-slate-600">The text cites no project source.</p> : (
          <table className="w-full text-left text-sm">
            <caption className="sr-only">Citation keys and the project sources they stand for</caption>
            <thead><tr className="border-b border-slate-200 text-xs text-slate-600">
              <th scope="col" className="py-1 pr-3">Key</th><th scope="col" className="py-1 pr-3">Source</th>
              <th scope="col" className="py-1">Kind</th>
            </tr></thead>
            <tbody>{w.citations.map((c) => (
              <tr key={c.marker} className="border-b border-slate-100 align-top">
                <td className="py-1 pr-3 font-mono text-xs">{c.marker}</td><td className="py-1 pr-3">{c.label}</td>
                <td className="py-1 text-xs text-slate-600">{c.sourceId ? "Project source" : "Project document"}</td>
              </tr>
            ))}</tbody>
          </table>
        )}
        {w.references.length > 0 && (
          <>
            <h3 className="mb-1 mt-4 text-sm font-semibold">References</h3>
            <ul className="space-y-1 text-sm">{w.references.map((r) => <li key={r}>{r}</li>)}</ul>
          </>
        )}
      </section>
    </>
  );
}

const SEVERITY: Record<string, string> = { MAJOR: "Major", MINOR: "Minor", SUGGESTION: "Suggestion" };
const CATEGORY: Record<string, string> = {
  ARGUMENT: "Argument", EVIDENCE: "Evidence", METHOD: "Method", CONSISTENCY: "Consistency", LIMITATION: "Limitation",
  CITATION: "Citation", CLARITY: "Clarity", OTHER: "Other",
};
const CITATION: Record<string, string> = {
  VERIFIED: "Verified", MISMATCH: "Metadata differs", NOT_FOUND: "Not found", RETRACTED: "Retracted",
  UNVERIFIED: "Not verified",
};
const CHECKED_BY: Record<string, string> = { TOOL: "Agent's tool", PLATFORM: "Platform", NOT_CHECKED: "Not checked" };

/** Ch.12.11: strengths, located issues by severity, unsupported claims and the citation check table. */
export function ReviewView({ raw }: { raw: Record<string, unknown> }) {
  const r = review(raw);
  const order = ["MAJOR", "MINOR", "SUGGESTION"];
  const issues = [...r.issues].sort((a, b) => order.indexOf(a.severity) - order.indexOf(b.severity));
  return (
    <>
      <Alert tone="info" title="Feedback, not a decision">
        This review points to places in the text and suggests improvements. It is not peer review and gives no
        accept or reject verdict.
      </Alert>
      {r.strengths.length > 0 && (
        <section aria-labelledby="strengths-h">
          <h2 id="strengths-h" className="mb-2 text-lg font-semibold">Strengths</h2>
          <ul className="list-disc space-y-1 pl-5 text-sm">{r.strengths.map((s, i) => <li key={i}>{s}</li>)}</ul>
        </section>
      )}
      <section aria-labelledby="issues-h">
        <h2 id="issues-h" className="mb-1 text-lg font-semibold">Issues ({issues.length})</h2>
        <p className="mb-2 text-xs text-slate-600">
          Each issue quotes the place it is about; issues whose quote was not found in the text were removed.
        </p>
        {issues.length === 0 ? <p className="text-sm text-slate-600">No issue was found at a located position.</p> : (
          <ol className="space-y-3">
            {issues.map((i, n) => (
              <li key={n} className="rounded-md border border-slate-200 bg-white p-3 text-sm">
                <p className="flex flex-wrap items-center gap-2">
                  <span className={`rounded px-1.5 py-0.5 text-xs font-semibold ${i.severity === "MAJOR"
                    ? "bg-red-100 text-red-900" : i.severity === "MINOR" ? "bg-amber-100 text-amber-950"
                    : "bg-slate-100 text-slate-800"}`}>{SEVERITY[i.severity] ?? i.severity}</span>
                  <span className="text-xs text-slate-700">{CATEGORY[i.category] ?? i.category}</span>
                  {(i.page || i.section) && (
                    <span className="text-xs text-slate-600">
                      {[i.page ? `page ${i.page}` : null, i.section].filter(Boolean).join(" · ")}
                    </span>
                  )}
                </p>
                <blockquote className="mt-2 border-l-4 border-slate-300 pl-3 italic text-slate-800">{i.quote}</blockquote>
                <p className="mt-2">{i.explanation}</p>
                <p className="mt-1"><span className="font-medium">Suggestion:</span> {i.suggestion}</p>
                {i.flags.includes("HARSH_WORDING") && (
                  <p className="mt-1 text-xs text-amber-900">
                    <span aria-hidden>⚠ </span>Platform check: harsh wording. Rephrase it before sharing this feedback.
                  </p>
                )}
              </li>
            ))}
          </ol>
        )}
      </section>
      {r.unsupported.length > 0 && (
        <section aria-labelledby="unsupported-h">
          <h2 id="unsupported-h" className="mb-2 text-lg font-semibold">Unsupported claims</h2>
          <ul className="space-y-2 text-sm">
            {r.unsupported.map((c, i) => (
              <li key={i} className="rounded-md border border-slate-200 bg-white p-3">
                <blockquote className="italic text-slate-800">“{c.quote}”{c.page ? ` (page ${c.page})` : ""}</blockquote>
                <p className="mt-1 text-slate-700">{c.reason}</p>
              </li>
            ))}
          </ul>
        </section>
      )}
      <section aria-labelledby="citecheck-h">
        <h2 id="citecheck-h" className="mb-2 text-lg font-semibold">Citation checks</h2>
        {r.citations.length === 0 ? <p className="text-sm text-slate-600">No reference was found to check.</p> : (
          <table className="w-full text-left text-sm">
            <caption className="sr-only">References and their verification status</caption>
            <thead><tr className="border-b border-slate-200 text-xs text-slate-600">
              <th scope="col" className="py-1 pr-3">Reference</th><th scope="col" className="py-1 pr-3">DOI</th>
              <th scope="col" className="py-1 pr-3">Status</th><th scope="col" className="py-1">Checked by</th>
            </tr></thead>
            <tbody>{r.citations.map((c, i) => (
              <tr key={i} className="border-b border-slate-100 align-top">
                <td className="py-1 pr-3">{c.reference}</td>
                <td className="py-1 pr-3 font-mono text-xs">{c.doi ?? "–"}</td>
                <td className={`py-1 pr-3 ${["NOT_FOUND", "RETRACTED", "MISMATCH"].includes(c.status)
                  ? "font-medium text-red-800" : c.status === "UNVERIFIED" ? "text-amber-900" : ""}`}>
                  {CITATION[c.status] ?? c.status}</td>
                <td className="py-1 text-xs">{CHECKED_BY[c.checkedBy] ?? c.checkedBy}</td>
              </tr>
            ))}</tbody>
          </table>
        )}
        <p className="mt-1 text-xs text-slate-600">
          A DOI missing from one registry is not proof of fabrication; &quot;Not verified&quot; means it could not be checked.
        </p>
      </section>
    </>
  );
}
