import type { Metadata } from "next";
import { Suspense } from "react";
import { Loading } from "@/components/ui/Status";
import { ExecutionMonitor } from "@/features/executions/ExecutionMonitor";

export const metadata: Metadata = { title: "Runs" };

export default function Page() {
  return (
    <Suspense fallback={<Loading />}>
      <ExecutionMonitor />
    </Suspense>
  );
}
