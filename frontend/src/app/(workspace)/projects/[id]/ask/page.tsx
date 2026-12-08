import type { Metadata } from "next";
import { Suspense } from "react";
import { Loading } from "@/components/ui/Status";
import { AskPage } from "@/features/recommendations/AskPage";

export const metadata: Metadata = { title: "Ask" };

export default function Page() {
  return (
    <Suspense fallback={<Loading />}>
      <AskPage />
    </Suspense>
  );
}
