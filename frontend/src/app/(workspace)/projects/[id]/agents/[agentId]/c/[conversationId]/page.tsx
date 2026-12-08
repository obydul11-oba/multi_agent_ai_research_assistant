import type { Metadata } from "next";
import { Suspense } from "react";
import { Loading } from "@/components/ui/Status";
import { WorkspacePage } from "@/features/workspace/WorkspacePage";

export const metadata: Metadata = { title: "Agent workspace" };

export default function Page() {
  return (
    <Suspense fallback={<Loading />}>
      <WorkspacePage />
    </Suspense>
  );
}
