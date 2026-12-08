import { Fragment } from "react";
import { ExternalLink } from "./ExternalLink";

/**
 * A small Markdown renderer for model-written text (Ch.21.8: "Markdown is sanitised; remote images are not loaded;
 * external links show their domain"). It builds React elements only — no HTML from the text is ever interpreted —
 * and supports headings, paragraphs, lists, block quotes, tables, code, bold, italics and links. Images become a
 * note with their alt text.
 */
export function SafeMarkdown({ text }: { text: string }) {
  return <div className="space-y-3 text-sm leading-relaxed text-slate-900">{blocks(text)}</div>;
}

function blocks(text: string): React.ReactNode[] {
  const lines = text.replace(/\r\n?/g, "\n").split("\n");
  const out: React.ReactNode[] = [];
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    if (!line.trim()) { i++; continue; }
    if (line.startsWith("```")) {
      const code: string[] = [];
      i++;
      while (i < lines.length && !lines[i].startsWith("```")) code.push(lines[i++]);
      i++;
      out.push(<pre key={out.length} className="overflow-x-auto rounded bg-slate-100 p-3 text-xs">{code.join("\n")}</pre>);
      continue;
    }
    const h = /^(#{1,6})\s+(.*)$/.exec(line);
    if (h) {
      const level = Math.min(h[1].length + 1, 6);
      const Tag = `h${level}` as "h2";
      out.push(<Tag key={out.length} className="font-semibold text-slate-900">{inline(h[2])}</Tag>);
      i++;
      continue;
    }
    if (/^\s*[-*+]\s+/.test(line) || /^\s*\d+[.)]\s+/.test(line)) {
      const ordered = /^\s*\d+[.)]\s+/.test(line);
      const items: string[] = [];
      while (i < lines.length && (ordered ? /^\s*\d+[.)]\s+/ : /^\s*[-*+]\s+/).test(lines[i])) {
        items.push(lines[i].replace(ordered ? /^\s*\d+[.)]\s+/ : /^\s*[-*+]\s+/, ""));
        i++;
      }
      const List = ordered ? "ol" : "ul";
      out.push(<List key={out.length} className={`${ordered ? "list-decimal" : "list-disc"} space-y-1 pl-5`}>
        {items.map((it, k) => <li key={k}>{inline(it)}</li>)}
      </List>);
      continue;
    }
    if (line.startsWith(">")) {
      const quote: string[] = [];
      while (i < lines.length && lines[i].startsWith(">")) quote.push(lines[i++].replace(/^>\s?/, ""));
      out.push(<blockquote key={out.length} className="border-l-4 border-slate-300 pl-3 text-slate-700">{inline(quote.join(" "))}</blockquote>);
      continue;
    }
    if (line.trim().startsWith("|") && i + 1 < lines.length && /^\s*\|?\s*:?-{2,}/.test(lines[i + 1])) {
      const row = (l: string) => l.trim().replace(/^\||\|$/g, "").split("|").map((c) => c.trim());
      const head = row(line);
      i += 2;
      const body: string[][] = [];
      while (i < lines.length && lines[i].trim().startsWith("|")) body.push(row(lines[i++]));
      out.push(
        <div key={out.length} className="overflow-x-auto">
          <table className="min-w-full border-collapse text-xs">
            <thead><tr>{head.map((c, k) => <th key={k} scope="col" className="border border-slate-300 bg-slate-50 px-2 py-1 text-left">{inline(c)}</th>)}</tr></thead>
            <tbody>{body.map((r, k) => <tr key={k}>{r.map((c, j) => <td key={j} className="border border-slate-300 px-2 py-1 align-top">{inline(c)}</td>)}</tr>)}</tbody>
          </table>
        </div>);
      continue;
    }
    const para: string[] = [];
    while (i < lines.length && lines[i].trim() && !/^(#{1,6}\s|```|>|\s*[-*+]\s|\s*\d+[.)]\s|\s*\|)/.test(lines[i])) {
      para.push(lines[i++]);
    }
    if (para.length === 0) para.push(lines[i++]);
    out.push(<p key={out.length}>{inline(para.join(" "))}</p>);
  }
  return out;
}

const INLINE = /(!\[([^\]]*)\]\(([^)\s]*)[^)]*\))|(\[([^\]]+)\]\(([^)\s]*)[^)]*\))|(\*\*([^*]+)\*\*)|(`([^`]+)`)|(\*([^*]+)\*)|(_([^_]+)_)/g;

/** Inline spans; anything unrecognised stays literal text. */
export function inline(text: string): React.ReactNode[] {
  const out: React.ReactNode[] = [];
  let last = 0;
  for (const m of text.matchAll(INLINE)) {
    if (m.index! > last) out.push(text.slice(last, m.index));
    const k = out.length;
    if (m[1]) out.push(<span key={k} className="text-xs text-slate-600">[image not loaded{m[2] ? `: ${m[2]}` : ""}]</span>);
    else if (m[4]) out.push(<ExternalLink key={k} href={m[6]}>{m[5]}</ExternalLink>);
    else if (m[7]) out.push(<strong key={k}>{m[8]}</strong>);
    else if (m[9]) out.push(<code key={k} className="rounded bg-slate-100 px-1 text-xs">{m[10]}</code>);
    else if (m[11]) out.push(<em key={k}>{m[12]}</em>);
    else if (m[13]) out.push(<em key={k}>{m[14]}</em>);
    last = m.index! + m[0].length;
  }
  if (last < text.length) out.push(text.slice(last));
  return out.map((n, k) => <Fragment key={k}>{n}</Fragment>);
}

/** Splits `text` around the first occurrence of `quote` (whitespace and case ignored) for highlighting. */
export function locate(text: string, quote: string): [string, string, string] | null {
  const q = quote.trim();
  if (!q) return null;
  const norm = (s: string) => s.replace(/\s+/g, " ").toLowerCase();
  // Map positions of the whitespace-collapsed text back to the original.
  const map: number[] = [];
  let collapsed = "";
  for (let i = 0; i < text.length; i++) {
    const ch = /\s/.test(text[i]) ? " " : text[i];
    if (ch === " " && collapsed.endsWith(" ")) continue;
    map.push(i);
    collapsed += ch;
  }
  const at = norm(collapsed).indexOf(norm(q));
  if (at < 0) return null;
  const start = map[at];
  const endIdx = at + norm(q).length - 1;
  const end = (map[endIdx] ?? text.length - 1) + 1;
  return [text.slice(0, start), text.slice(start, end), text.slice(end)];
}
