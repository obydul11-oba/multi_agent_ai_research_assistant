"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, call } from "@/lib/api-client/client";
import { keys } from "@/lib/query";

/** The project's CSV data files (FR-18), newest first. */
export function useDataFiles(projectId: string, enabled = true) {
  return useQuery({
    enabled,
    queryKey: keys.dataFiles(projectId),
    queryFn: async () => (await call(api.GET("/api/v1/projects/{projectId}/data-files", {
      params: { path: { projectId } },
    }))).items ?? [],
  });
}

export function useDeleteDataFile(projectId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (dataFileId: string) => call(api.DELETE("/api/v1/projects/{projectId}/data-files/{dataFileId}", {
      params: { path: { projectId, dataFileId } },
    })),
    onSuccess: () => void qc.invalidateQueries({ queryKey: keys.dataFiles(projectId) }),
  });
}

/** READY files as picker options for a `data_file_id` field; fetched only when the form has one. */
export function useReadyDataFiles(projectId: string, enabled: boolean) {
  const files = useDataFiles(projectId, enabled);
  return (files.data ?? []).filter((f) => f.status === "READY")
    .map((f) => ({ dataFileId: f.dataFileId!, filename: f.filename ?? "", rowCount: f.rowCount }));
}
