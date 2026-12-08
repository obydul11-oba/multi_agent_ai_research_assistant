import type { Metadata } from "next";
import { Planned } from "@/components/shell/Planned";

export const metadata: Metadata = { title: "Agents" };

export default function Page() {
  return <Planned title="Agents" purpose="The agents you can run in this project, with what they need." />;
}
