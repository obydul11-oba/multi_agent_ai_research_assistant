import type { Metadata } from "next";
import { Planned } from "@/components/shell/Planned";

export const metadata: Metadata = { title: "Runs" };

export default function Page() {
  return <Planned title="Runs" purpose="Every agent run in this project, with progress and results." />;
}
