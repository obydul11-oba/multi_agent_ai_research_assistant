/** The host of an http(s) URL, or null for anything else (javascript:, data:, relative...). */
export function safeHost(url: string | null | undefined): string | null {
  if (!url) return null;
  try {
    const u = new URL(url);
    return u.protocol === "https:" || u.protocol === "http:" ? u.host : null;
  } catch {
    return null;
  }
}

export function doiUrl(doi: string | null | undefined): string | null {
  return doi ? `https://doi.org/${encodeURI(doi)}` : null;
}

/**
 * An external link that always shows its domain (Ch.21.8) and opens without giving the page access to this one.
 * Anything that is not http(s) is shown as plain text.
 */
export function ExternalLink({ href, children }: { href: string | null | undefined; children: React.ReactNode }) {
  const host = safeHost(href);
  if (!host) return <span>{children}</span>;
  return (
    <a href={href!} target="_blank" rel="noopener noreferrer nofollow" className="text-indigo-800 underline">
      {children} <span className="text-xs text-slate-600">({host})</span>
    </a>
  );
}
