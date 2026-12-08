import { ArrowRight, Network, Rocket, Sparkles } from "lucide-react";
import { AgentIcon, agentVisual } from "@/features/agents/agentVisuals";
import { CreateProjectButton } from "./CreateProjectDialog";

interface HeroAgent {
  agentId: string;
  name: string;
}

/**
 * Dashboard banner: welcome, what the workspace does, the two ways to begin, and the enabled agents around the
 * project they share. The agents are the ones the API lists (nothing invented); the picture side is hidden on small
 * screens, where the agent list below the projects carries the same information.
 */
export function DashboardHero({ name, agents }: { name: string; agents: HeroAgent[] }) {
  const shown = agents.slice(0, 9);
  const left = shown.slice(0, 4);
  const top = shown.slice(4, 5);
  const right = shown.slice(5, 9);

  return (
    <section className="relative mb-10 overflow-hidden rounded-2xl border border-indigo-100 bg-linear-to-br
                        from-indigo-50 via-white to-sky-50 px-6 py-8 sm:px-10 sm:py-10">
      <div aria-hidden className="pointer-events-none absolute -top-24 -right-24 size-80 rounded-full bg-indigo-200/40 blur-3xl" />
      <div aria-hidden className="pointer-events-none absolute -bottom-32 left-1/3 size-80 rounded-full bg-sky-200/40 blur-3xl" />

      <div className="relative grid items-center gap-10 xl:grid-cols-2">
        <div>
          <p className="inline-flex items-center gap-2 rounded-full border border-indigo-100 bg-white/80 px-3 py-1 text-xs
                        font-medium text-indigo-800 shadow-sm">
            <Sparkles aria-hidden className="size-3.5" />
            Multi-agent research workspace
          </p>
          <h1 className="mt-5 text-base font-semibold text-slate-700">Welcome, {name}</h1>
          <p className="mt-1 text-4xl leading-tight font-extrabold tracking-tight text-slate-900 sm:text-5xl xl:text-[2.75rem]">
            Multi-Agent AI <span className="sm:block"><span className="text-indigo-700">Research</span> Workspace</span>
          </p>
          <p className="mt-4 max-w-md text-base text-slate-600">
            Specialised AI agents help you discover papers, analyse data and write with confidence. Every result shows
            its evidence, and nothing joins your project until you approve it.
          </p>
          <div className="mt-6 flex flex-wrap items-center gap-3">
            <CreateProjectButton
              className="shadow-sm"
              label={<><Rocket aria-hidden className="size-4" />Start a new project<ArrowRight aria-hidden className="size-4" /></>}
            />
            <a href="#agents-heading"
               className="inline-flex items-center gap-2 rounded-md border border-slate-300 bg-white px-3.5 py-2 text-sm
                          font-medium text-slate-900 shadow-sm hover:bg-slate-50 focus-visible:outline-2
                          focus-visible:outline-offset-2 focus-visible:outline-indigo-600">
              Explore the agents
            </a>
          </div>
          {shown.length > 0 && (
            <div className="mt-6 flex items-center gap-3">
              <div aria-hidden className="flex -space-x-2">
                {shown.slice(0, 5).map((a) => (
                  <span key={a.agentId} className="rounded-lg ring-2 ring-white"><AgentIcon agentId={a.agentId} size="sm" /></span>
                ))}
              </div>
              <p className="text-sm text-slate-600">
                {agents.length} specialised {agents.length === 1 ? "agent" : "agents"} ready to work on your projects
              </p>
            </div>
          )}
        </div>

        {shown.length > 0 && (
          <>
            {/* Screen readers get the agents as a plain list; the picture beside it is decoration. */}
            <ul className="sr-only" aria-label="Agents in the workspace">
              {shown.map((a) => <li key={a.agentId}>{a.name}</li>)}
            </ul>
            <div aria-hidden className="relative hidden py-4 xl:block">
              <div className="absolute inset-x-0 inset-y-0 rounded-[50%] border border-indigo-200/70" />
              <div className="absolute inset-x-16 inset-y-12 rounded-[50%] border border-indigo-200/60" />
              <div className="relative grid grid-cols-[minmax(0,1fr)_auto_minmax(0,1fr)] items-center gap-x-3">
                <Column agents={left} align="end" />
                <div className="flex flex-col items-center gap-4">
                  {top.map((a) => <Chip key={a.agentId} agent={a} />)}
                  <Hub />
                </div>
                <Column agents={right} align="start" />
              </div>
            </div>
          </>
        )}
      </div>
    </section>
  );
}

function Column({ agents, align }: { agents: HeroAgent[]; align: "start" | "end" }) {
  return (
    <div className={`flex flex-col gap-3 ${align === "end" ? "items-end" : "items-start"}`}>
      {agents.map((a, i) => (
        <Chip key={a.agentId} agent={a}
              className={i % 2 === 1 ? (align === "end" ? "mr-4" : "ml-4") : ""} />
      ))}
    </div>
  );
}

function Chip({ agent, className = "" }: { agent: HeroAgent; className?: string }) {
  const { short } = agentVisual(agent.agentId, agent.name);
  return (
    <div className={`flex w-40 items-center gap-2 rounded-xl border border-white bg-white/90 px-3 py-2 shadow-md
                    shadow-indigo-900/5 backdrop-blur ${className}`}>
      <AgentIcon agentId={agent.agentId} size="sm" />
      <span className="text-xs leading-snug font-semibold text-slate-800">{short}</span>
    </div>
  );
}

function Hub() {
  return (
    <div className="flex size-28 flex-col items-center justify-center gap-2 rounded-2xl bg-white shadow-lg
                                shadow-indigo-900/10 ring-1 ring-indigo-100">
      <span className="inline-flex size-11 items-center justify-center rounded-xl bg-linear-to-br from-indigo-600
                       to-blue-500 text-white shadow">
        <Network className="size-6" />
      </span>
      <span className="text-center text-xs leading-tight font-semibold text-slate-800">
        Your project
        <span className="block font-normal text-slate-500">shared knowledge</span>
      </span>
    </div>
  );
}
