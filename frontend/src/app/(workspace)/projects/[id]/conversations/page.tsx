import type { Metadata } from "next";
import { Planned } from "@/components/shell/Planned";

export const metadata: Metadata = { title: "Conversations" };

export default function Page() {
  return <Planned title="Conversations" purpose="Your threads with each agent." />;
}
