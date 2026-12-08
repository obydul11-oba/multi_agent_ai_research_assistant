import { Suspense } from "react";
import { AppShell } from "@/components/shell/AppShell";
import { Loading } from "@/components/ui/Status";

/** Everything behind sign-in. The shell depends on the session and the URL, so it renders in the browser. */
export default function WorkspaceLayout({ children }: { children: React.ReactNode }) {
  return (
    <Suspense fallback={<Loading />}>
      <AppShell>{children}</AppShell>
    </Suspense>
  );
}
