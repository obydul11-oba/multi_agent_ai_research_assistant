"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, call } from "@/lib/api-client/client";
import type { Recommendations } from "@/lib/api-client/types";
import { keys } from "@/lib/query";

/** Ranks agents for a request (Ch.20.6). Nothing runs. */
export function useRecommend(projectId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (requestText: string) => call(api.POST("/api/v1/projects/{projectId}/recommendations", {
      params: { path: { projectId } }, body: { requestText },
    })),
    // The create answer leaves out the request text (the caller has it); the cached copy needs it for the prefill.
    onSuccess: (r: Recommendations, requestText) => {
      if (r.requestId) qc.setQueryData(keys.recommendation(projectId, r.requestId), { ...r, requestText });
    },
  });
}

export function useRecommendation(projectId: string, requestId: string | undefined) {
  return useQuery({
    queryKey: keys.recommendation(projectId, requestId ?? ""),
    queryFn: () => call(api.GET("/api/v1/projects/{projectId}/recommendations/{requestId}", {
      params: { path: { projectId, requestId: requestId! } },
    })),
    enabled: !!requestId,
  });
}

export function useDismiss(projectId: string, requestId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (recommendationId: string) => call(api.POST(
      "/api/v1/projects/{projectId}/recommendations/{requestId}/items/{recommendationId}/dismiss",
      { params: { path: { projectId, requestId, recommendationId } } })),
    onSuccess: (_, recommendationId) => qc.setQueryData(keys.recommendation(projectId, requestId),
      (old: Recommendations | undefined) => old && {
        ...old,
        recommendations: old.recommendations?.map((r) =>
          r.recommendationId === recommendationId ? { ...r, userDecision: "DISMISSED" } : r),
      }),
  });
}

export const BAND_TEXT: Record<string, { label: string; icon: string }> = {
  STRONG: { label: "Strong match", icon: "●●●" },
  POSSIBLE: { label: "Possible match", icon: "●●○" },
  WEAK: { label: "Weak match", icon: "●○○" },
};
