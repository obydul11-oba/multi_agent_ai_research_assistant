"use client";

import Link from "next/link";
import { Alert } from "@/components/ui/Alert";
import { EmptyState, Loading } from "@/components/ui/Status";
import { useAgents } from "@/features/agents/api";
import { AgentIcon } from "@/features/agents/agentVisuals";
import { useMe } from "@/features/auth/api";
import { describe } from "@/lib/api-client/client";
import { useProjects } from "./api";
import { DashboardHero } from "./DashboardHero";
import { ProjectCard } from "./ProjectCard";
import { RequestBox } from "./RequestBox";

/** Screen 2 (Ch.21.2): banner, request box, projects and available agents, with a first-use state. */
export function Dashboard() {
  const me = useMe();
  const projects = useProjects("ACTIVE");
  const agents = useAgents();
  const items = projects.data?.pages.flatMap((p) => p.items ?? []) ?? [];

  return (
    <main id="main" className="mx-auto max-w-6xl px-6 py-8">
      <DashboardHero name={me.data?.displayName ?? ""}
                     agents={(agents.data?.items ?? []).map((a) => ({ agentId: a.agentId ?? "", name: a.name ?? "" }))} />
      {projects.isSuccess && <RequestBox projects={items} />}
      <section aria-labelledby="projects-heading">
        <div className="mb-3 flex items-baseline justify-between">
          <h2 id="projects-heading" className="text-lg font-semibold">Your projects</h2>
          {items.length > 0 && <Link href="/projects" className="text-sm text-indigo-800 underline">All projects</Link>}
        </div>
        {projects.isPending && <Loading />}
        {projects.isError && <Alert tone="error" title="Projects could not be loaded">{describe(projects.error)}</Alert>}
        {projects.isSuccess && items.length === 0 && (
          <EmptyState title="Start your first project">
            <ol className="mx-auto mt-2 max-w-md list-decimal space-y-1 text-left">
              <li>Create a project with your research topic.</li>
              <li>Upload the papers you are working with.</li>
              <li>Describe what you need: the workspace recommends an agent and explains why.</li>
              <li>Review what the agent found before it becomes project knowledge.</li>
            </ol>
          </EmptyState>
        )}
        <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {items.slice(0, 6).map((p) => <ProjectCard key={p.id} project={p} />)}
        </ul>
      </section>
      <section aria-labelledby="agents-heading" className="mt-10">
        <h2 id="agents-heading" className="mb-3 scroll-mt-6 text-lg font-semibold">Available agents</h2>
        {agents.isPending && <Loading />}
        {agents.isError && <Alert tone="error" title="Agents could not be loaded">{describe(agents.error)}</Alert>}
        {agents.isSuccess && (agents.data.items ?? []).length === 0 && (
          <EmptyState title="No agents are enabled">An administrator has to publish the agent catalog.</EmptyState>
        )}
        <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {(agents.data?.items ?? []).map((a) => (
            <li key={a.agentId} className="flex gap-3 rounded-lg border border-slate-200 bg-white p-4">
              <AgentIcon agentId={a.agentId ?? ""} />
              <div className="min-w-0">
                <h3 className="font-medium text-slate-900">{a.name}</h3>
                <p className="mt-1 text-sm text-slate-600">{a.description}</p>
                <p className="mt-2 text-xs text-slate-500">Version {a.version}</p>
              </div>
            </li>
          ))}
        </ul>
      </section>
    </main>
  );
}
