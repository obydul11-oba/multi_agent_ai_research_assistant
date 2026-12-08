import type { Metadata } from "next";
import { Suspense } from "react";
import { Loading } from "@/components/ui/Status";
import { ConversationHistory } from "@/features/conversations/ConversationHistory";

export const metadata: Metadata = { title: "Conversations" };

export default function Page() {
  return (
    <Suspense fallback={<Loading />}>
      <ConversationHistory />
    </Suspense>
  );
}
