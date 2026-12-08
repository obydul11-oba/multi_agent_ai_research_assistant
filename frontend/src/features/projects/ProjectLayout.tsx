"use client";

import Link from "next/link";
import { useParams, usePathname } from "next/navigation";
import { Alert } from "@/components/ui/Alert";
import { Badge } from "@/components/ui/Status";
import { ApiError, describe } from "@/lib/api-client/client";
import { useProject } from "./api";

/** Ch.21.2 screens 4-11, in the order of the research flow. */
export const PROJECT_SECTIONS = [
  { href: "", label: "Overview" },
  { href: "/ask", label: "Ask" },
  { href: "/agents", label: "Agents" },
  { href: "/conversations", label: "Conversations" },
  { href: "/documents", label: "Documents" },
  { href: "/knowledge", label: "Knowledge" },
  { href: "/executions", label: "Runs" },
] as const;

/** Ch.21.4 ProjectLayout: the project's navigation beside its page. A project you cannot see is "not found". */
export function ProjectLayout({ children }: { children: React.ReactNode }) {
  const { id } = useParams<{ id: string }>();
  const pathname = usePathname();
  const project = useProject(id);

  if (project.isError) {
    const missing = project.error instanceof ApiError && project.error.status === 404;
    return (
      <main id="main" className="mx-auto max-w-lg px-6 py-16">
        <Alert tone="error" title={missing ? "Project not found" : "The project could not be loaded"}>
          {missing ? "It does not exist, or you do not have access to it." : describe(project.error)}{" "}
          <Link href="/projects" className="underline">Back to projects</Link>
        </Alert>
      </main>
    );
  }
  const base = `/projects/${id}`;
  return (
    <div className="flex">
      <nav aria-label="Project" className="w-56 shrink-0 border-r border-slate-200 bg-white px-3 py-6 min-h-[calc(100vh-3rem)]">
        <p className="truncate px-2 text-sm font-semibold text-slate-900" title={project.data?.name}>
          {project.data?.name ?? "\u00a0"}
        </p>
        {project.data?.status === "ARCHIVED" && <p className="px-2 pt-1"><Badge tone="warning">Archived</Badge></p>}
        <ul className="mt-4 space-y-0.5">
          {PROJECT_SECTIONS.map((s) => {
            const href = base + s.href;
            const current = s.href === "" ? pathname === base : pathname.startsWith(href);
            return (
              <li key={s.label}>
                <Link href={href} aria-current={current ? "page" : undefined}
                      className={`block rounded-md px-2 py-1.5 text-sm ${current
                        ? "bg-indigo-50 font-medium text-indigo-900" : "text-slate-700 hover:bg-slate-100"}`}>
                  {s.label}
                </Link>
              </li>
            );
          })}
        </ul>
      </nav>
      {/* The page renders while the project loads (it reads the same cached query), so navigation stays instant. */}
      <main id="main" className="min-w-0 flex-1 px-8 py-8">{children}</main>
    </div>
  );
}
