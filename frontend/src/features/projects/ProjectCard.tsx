import Link from "next/link";
import { Badge } from "@/components/ui/Status";
import type { Project } from "@/lib/api-client/types";
import { ROLE_LABEL } from "./api";

export function ProjectCard({ project }: { project: Project }) {
  return (
    <li className="rounded-lg border border-slate-200 bg-white p-4 shadow-sm hover:border-indigo-300">
      <div className="flex items-start justify-between gap-2">
        <h3 className="font-medium">
          <Link href={`/projects/${project.id}`} className="text-slate-900 hover:underline">{project.name}</Link>
        </h3>
        <div className="flex shrink-0 gap-1">
          {project.status === "ARCHIVED" && <Badge tone="warning">Archived</Badge>}
          <Badge>{ROLE_LABEL[project.role ?? ""] ?? project.role}</Badge>
        </div>
      </div>
      {project.researchTopic && <p className="mt-1 line-clamp-2 text-sm text-slate-600">{project.researchTopic}</p>}
    </li>
  );
}
