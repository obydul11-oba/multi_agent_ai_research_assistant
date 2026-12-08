import type { Metadata } from "next";
import { Planned } from "@/components/shell/Planned";

export const metadata: Metadata = { title: "Ask" };

export default function Page() {
  return <Planned title="Ask" purpose="Describe what you need; the workspace recommends agents and explains why." />;
}
