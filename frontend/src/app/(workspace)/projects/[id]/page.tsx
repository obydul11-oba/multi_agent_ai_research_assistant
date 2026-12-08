import type { Metadata } from "next";
import { ProjectOverview } from "@/features/projects/ProjectOverview";

export const metadata: Metadata = { title: "Project" };

export default function ProjectPage() {
  return <ProjectOverview />;
}
