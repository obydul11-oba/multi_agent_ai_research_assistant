"use client";

import { useQueries, useQuery } from "@tanstack/react-query";
import { api, call } from "@/lib/api-client/client";
import type { AgentSummary } from "@/lib/api-client/types";
import { keys } from "@/lib/query";

/** Enabled agents (Ch.20.5). Disabled agents are never listed. */
export function useAgents() {
  return useQuery({
    queryKey: keys.agents,
    queryFn: () => call(api.GET("/api/v1/agents")),
    staleTime: 5 * 60_000,
  });
}

const agentQuery = (agentId: string) => ({
  queryKey: keys.agent(agentId),
  queryFn: () => call(api.GET("/api/v1/agents/{agentId}", { params: { path: { agentId } } })),
  staleTime: 5 * 60_000,
});

/** Details for the start form: input schema, tools, prerequisites. System instructions are never returned. */
export function useAgent(agentId: string | undefined) {
  return useQuery({ ...agentQuery(agentId ?? ""), enabled: !!agentId });
}

export function useAgentDetails(agentIds: string[]) {
  return useQueries({ queries: agentIds.map(agentQuery) });
}

/** The display name of an agent id, falling back to the id while the list loads. */
export function useAgentName(): (agentId: string | undefined) => string {
  const agents = useAgents();
  return (agentId) => agents.data?.items?.find((a: AgentSummary) => a.agentId === agentId)?.name ?? agentId ?? "";
}
