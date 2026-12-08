"use client";

import Link from "next/link";
import { useParams, usePathname, useRouter, useSearchParams } from "next/navigation";
import { useCallback, useState } from "react";
import { PageHeader } from "@/components/ui/Status";
import { EvidenceDrawer, type EvidenceTarget } from "@/features/evidence/EvidenceDrawer";
import { canEdit, useProject } from "@/features/projects/api";
import { FindingsPanel } from "./FindingsPanel";
import { HandoffsPanel } from "./HandoffsPanel";
import { NotesPanel } from "./NotesPanel";
import { SearchPanel } from "./SearchPanel";
import { SourcesPanel } from "./SourcesPanel";

const TABS = [
  { id: "findings", label: "Findings" },
  { id: "search", label: "Search" },
  { id: "sources", label: "Sources" },
  { id: "notes", label: "Notes" },
  { id: "handoffs", label: "Follow-ups" },
] as const;
type Tab = (typeof TABS)[number]["id"];

/** Parameters that belong to one tab, dropped when switching tabs. */
const TAB_PARAMS = ["status", "type", "stale", "finding", "inclusion", "verification", "handoffs", "from"];

/**
 * Ch.21.2 #8 Knowledge: search, the finding review queue, sources, notes and follow-up suggestions. The tab and its
 * filters live in the URL, so every view can be linked to (the result screen links to a finding and to follow-ups).
 */
export function KnowledgePage() {
  const { id: projectId } = useParams<{ id: string }>();
  const params = useSearchParams();
  const router = useRouter();
  const pathname = usePathname();
  const project = useProject(projectId);
  const editable = canEdit(project.data);
  const [evidence, setEvidence] = useState<EvidenceTarget | null>(null);
  const raw = params.get("tab");
  const tab: Tab = TABS.some((t) => t.id === raw) ? (raw as Tab) : "findings";

  const go = useCallback((changes: Record<string, string | undefined>) => {
    const next = new URLSearchParams(params.toString());
    for (const [k, v] of Object.entries(changes)) {
      if (v === undefined) next.delete(k); else next.set(k, v);
    }
    router.replace(`${pathname}?${next.toString()}`, { scroll: false });
  }, [params, pathname, router]);
  const setParam = useCallback((k: string, v: string | undefined) => go({ [k]: v }), [go]);
  const tabHref = (t: Tab) => {
    const next = new URLSearchParams(params.toString());
    TAB_PARAMS.forEach((k) => next.delete(k));
    next.set("tab", t);
    return `${pathname}?${next.toString()}`;
  };

  return (
    <div className="space-y-6">
      <PageHeader title="Knowledge" description="Search the project, review findings, sources, notes and follow-up suggestions." />
      {project.data && !editable && (
        <p className="text-sm text-slate-600">
          {project.data.status === "ARCHIVED" ? "This project is archived: everything is read-only." : "Viewers can read but not review."}
        </p>
      )}
      <nav aria-label="Knowledge sections" className="flex flex-wrap gap-1 border-b border-slate-200">
        {TABS.map((t) => (
          <Link key={t.id} href={tabHref(t.id)} scroll={false} aria-current={tab === t.id ? "page" : undefined}
                className={`-mb-px border-b-2 px-3 py-2 text-sm font-medium ${tab === t.id
                  ? "border-indigo-700 text-indigo-800" : "border-transparent text-slate-700 hover:text-slate-900"}`}>
            {t.label}
          </Link>
        ))}
      </nav>
      <section aria-label={TABS.find((t) => t.id === tab)!.label}>
        {tab === "findings" && <FindingsPanel projectId={projectId} editable={editable} params={params}
                                              setParam={setParam} onOpenEvidence={setEvidence} />}
        {tab === "search" && <SearchPanel projectId={projectId} onOpenEvidence={setEvidence}
                                          onOpenFinding={(id, status) => router.push(
                                            `${pathname}?tab=findings&status=${status ?? "ALL"}&finding=${id}`)}
                                          onOpenNotes={() => router.push(`${pathname}?tab=notes`)} />}
        {tab === "sources" && <SourcesPanel projectId={projectId} editable={editable} params={params} setParam={setParam} />}
        {tab === "notes" && <NotesPanel projectId={projectId} editable={editable} />}
        {tab === "handoffs" && <HandoffsPanel projectId={projectId} editable={editable} params={params} setParam={setParam} />}
      </section>
      <EvidenceDrawer projectId={projectId} target={evidence} onClose={() => setEvidence(null)} />
    </div>
  );
}
