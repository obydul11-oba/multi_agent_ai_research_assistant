"use client";

import { useQuery } from "@tanstack/react-query";
import { api, call } from "@/lib/api-client/client";
import { keys } from "@/lib/query";

/** Enabled agents (Ch.20.5). Disabled agents are never listed. */
export function useAgents() {
  return useQuery({
    queryKey: keys.agents,
    queryFn: () => call(api.GET("/api/v1/agents")),
    staleTime: 5 * 60_000,
  });
}
