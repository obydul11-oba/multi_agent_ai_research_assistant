import type { Metadata } from "next";
import { Suspense } from "react";
import { Loading } from "@/components/ui/Status";
import { AgentDirectory } from "@/features/agents/AgentDirectory";

export const metadata: Metadata = { title: "Agents" };

export default function Page() {
  return (
    <Suspense fallback={<Loading />}>
      <AgentDirectory />
    </Suspense>
  );
}
