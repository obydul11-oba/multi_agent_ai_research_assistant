import type { Metadata } from "next";
import { Suspense } from "react";
import { Loading } from "@/components/ui/Status";
import { ResultViewer } from "@/features/results/ResultViewer";

export const metadata: Metadata = { title: "Result" };

export default function Page() {
  return (
    <Suspense fallback={<Loading />}>
      <ResultViewer />
    </Suspense>
  );
}
