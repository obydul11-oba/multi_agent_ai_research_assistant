import type { Metadata } from "next";
import { Planned } from "@/components/shell/Planned";

export const metadata: Metadata = { title: "Knowledge" };

export default function Page() {
  return <Planned title="Knowledge" purpose="Search the project, review findings, sources, notes and handoffs." />;
}
