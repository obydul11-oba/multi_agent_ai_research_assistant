"use client";

import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { EmptyState, Loading, PageHeader } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import { type ListStatus, useProjects } from "./api";
import { CreateProjectButton } from "./CreateProjectDialog";
import { ProjectCard } from "./ProjectCard";

const FILTERS: { label: string; value: string }[] = [
  { label: "Active", value: "ACTIVE" },
  { label: "Archived", value: "ARCHIVED" },
  { label: "All", value: "all" },
];

/** Screen 3 (Ch.21.2). The status filter lives in the URL (Ch.21.6). */
export function ProjectList() {
  const params = useSearchParams();
  const filter = params.get("status") ?? "ACTIVE";
  const status: ListStatus = filter === "ARCHIVED" ? "ARCHIVED" : filter === "all" ? undefined : "ACTIVE";
  const projects = useProjects(status);
  const items = projects.data?.pages.flatMap((p) => p.items ?? []) ?? [];
  const deleted = params.get("deleted");

  return (
    <main id="main" className="mx-auto max-w-5xl px-6 py-8">
      <PageHeader title="Projects" actions={<CreateProjectButton />} />
      {deleted && (
        <div className="mb-4">
          <Alert tone="success" title="Project scheduled for deletion">
            {`"${deleted}" will be removed permanently after 30 days.`}
          </Alert>
        </div>
      )}
      <nav aria-label="Filter projects" className="mb-4 flex gap-1">
        {FILTERS.map((f) => (
          <Link key={f.value} href={`/projects?status=${f.value}`} aria-current={filter === f.value ? "page" : undefined}
                className={`rounded-md px-3 py-1.5 text-sm ${filter === f.value
                  ? "bg-indigo-700 text-white" : "text-slate-700 hover:bg-slate-100"}`}>
            {f.label}
          </Link>
        ))}
      </nav>
      {projects.isPending && <Loading />}
      {projects.isError && <Alert tone="error" title="Projects could not be loaded">{describe(projects.error)}</Alert>}
      {projects.isSuccess && items.length === 0 && (
        <EmptyState title={status === "ARCHIVED" ? "No archived projects" : "No projects yet"}>
          {status !== "ARCHIVED" && "Create a project, upload papers, then ask which agent can help."}
        </EmptyState>
      )}
      <ul className="grid gap-3 sm:grid-cols-2">
        {items.map((p) => <ProjectCard key={p.id} project={p} />)}
      </ul>
      {projects.hasNextPage && (
        <div className="mt-4 text-center">
          <Button variant="secondary" busy={projects.isFetchingNextPage} onClick={() => projects.fetchNextPage()}>
            Load more
          </Button>
        </div>
      )}
    </main>
  );
}
