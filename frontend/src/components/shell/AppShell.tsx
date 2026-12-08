"use client";

import { usePathname, useRouter, useSearchParams } from "next/navigation";
import { useEffect } from "react";
import { Alert } from "@/components/ui/Alert";
import { Loading } from "@/components/ui/Status";
import { useMe } from "@/features/auth/api";
import { describe } from "@/lib/api-client/client";
import { TopBar } from "./TopBar";

/**
 * Signed-in frame (Ch.21.4 AppShell). The web tier only redirects to sign-in when there is no session; every
 * permission is decided by the API (Ch.21.6 "do not duplicate authorisation logic in the web tier").
 */
export function AppShell({ children }: { children: React.ReactNode }) {
  const me = useMe();
  const router = useRouter();
  const pathname = usePathname();
  const search = useSearchParams().toString();

  useEffect(() => {
    if (me.data === null) {
      const next = pathname + (search ? `?${search}` : "");
      router.replace(`/login?next=${encodeURIComponent(next)}`);
    }
  }, [me.data, pathname, search, router]);

  if (me.isError) {
    return (
      <main id="main" className="mx-auto max-w-lg px-6 py-16">
        <Alert tone="error" title="The workspace could not be loaded">{describe(me.error)}</Alert>
      </main>
    );
  }
  if (me.data === null) return <Loading label="Redirecting to sign in…" />;
  // Pages render while the session loads (they fetch their own data), so navigation stays instant.
  return (
    <div className="min-h-screen">
      {me.data ? <TopBar me={me.data} /> : <div className="h-12 border-b border-slate-200 bg-white" />}
      {children}
    </div>
  );
}
