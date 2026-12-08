"use client";

import { QueryClientProvider } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { onUnauthenticated, setCsrfToken } from "@/lib/api-client/client";
import { keys, makeQueryClient } from "@/lib/query";

export function Providers({ children }: { children: React.ReactNode }) {
  const [qc] = useState(makeQueryClient);
  // A 401 after sign-in means the session is gone: forget the user and everything cached for them (Ch.21.6).
  // Before the session is known, GET /auth/me itself answers the question.
  useEffect(() => onUnauthenticated(() => {
    if (!qc.getQueryData(keys.me)) return;
    setCsrfToken(null);
    qc.clear();
    qc.setQueryData(keys.me, null);
  }), [qc]);
  return <QueryClientProvider client={qc}>{children}</QueryClientProvider>;
}
