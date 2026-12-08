import type { Metadata } from "next";
import { Planned } from "@/components/shell/Planned";

export const metadata: Metadata = { title: "Documents" };

export default function Page() {
  return <Planned title="Documents" purpose="Upload papers and follow their processing." />;
}
