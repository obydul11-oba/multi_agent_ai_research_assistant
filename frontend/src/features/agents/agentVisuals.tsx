import {
  BookOpen, Bot, ChartColumnBig, ChartNoAxesCombined, ClipboardCheck, Compass, Database, Lightbulb, Search, SquarePen,
  type LucideIcon,
} from "lucide-react";

/** Icon, short label and colour tile per agent (icons: lucide-react, ISC licence). Unknown agents get a neutral bot. */
export interface AgentVisual {
  Icon: LucideIcon;
  short: string;
  tile: string;
}

const VISUALS: Record<string, AgentVisual> = {
  "research-discovery": { Icon: Search, short: "Research Discovery", tile: "bg-blue-100 text-blue-700" },
  "literature-review": { Icon: BookOpen, short: "Literature Review", tile: "bg-violet-100 text-violet-700" },
  "research-gap": { Icon: ChartNoAxesCombined, short: "Gap Analysis", tile: "bg-emerald-100 text-emerald-700" },
  "question-hypothesis": { Icon: Lightbulb, short: "Research Questions", tile: "bg-amber-100 text-amber-700" },
  "methodology": { Icon: Compass, short: "Methodology", tile: "bg-sky-100 text-sky-700" },
  "dataset-discovery": { Icon: Database, short: "Dataset Discovery", tile: "bg-cyan-100 text-cyan-800" },
  "statistical-analysis": { Icon: ChartColumnBig, short: "Statistical Analysis", tile: "bg-purple-100 text-purple-700" },
  "academic-writing": { Icon: SquarePen, short: "Academic Writing", tile: "bg-green-100 text-green-700" },
  "critical-reviewer": { Icon: ClipboardCheck, short: "Critical Review", tile: "bg-rose-100 text-rose-700" },
};

export function agentVisual(agentId: string, name?: string): AgentVisual {
  return VISUALS[agentId] ?? { Icon: Bot, short: (name ?? agentId).replace(/ Agent$/, ""), tile: "bg-slate-100 text-slate-700" };
}

export function AgentIcon({ agentId, size = "md" }: { agentId: string; size?: "sm" | "md" }) {
  const { Icon, tile } = agentVisual(agentId);
  const box = size === "sm" ? "size-8 rounded-lg" : "size-10 rounded-xl";
  return (
    <span aria-hidden className={`inline-flex shrink-0 items-center justify-center ${box} ${tile}`}>
      <Icon className={size === "sm" ? "size-4" : "size-5"} strokeWidth={2} />
    </span>
  );
}
