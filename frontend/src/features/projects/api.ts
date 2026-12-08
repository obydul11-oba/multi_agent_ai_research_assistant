"use client";

import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, call } from "@/lib/api-client/client";
import type { CreateProjectBody, Project, UpdateProjectBody } from "@/lib/api-client/types";
import { keys } from "@/lib/query";

export type ListStatus = "ACTIVE" | "ARCHIVED" | undefined;

/** The user's projects, newest first, a page at a time (Ch.20.1 cursor paging). */
export function useProjects(status: ListStatus) {
  return useInfiniteQuery({
    queryKey: keys.projects(status),
    queryFn: ({ pageParam }) => call(api.GET("/api/v1/projects", {
      params: { query: { status, cursor: pageParam, limit: 20 } },
    })),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });
}

export function useProject(projectId: string) {
  return useQuery({
    queryKey: keys.project(projectId),
    queryFn: () => call(api.GET("/api/v1/projects/{projectId}", { params: { path: { projectId } } })),
  });
}

function useProjectWrite<V>(fn: (v: V) => Promise<Project>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: (project) => {
      if (project.id) {
        qc.setQueryData(keys.project(project.id), (old: Project | undefined) => ({ ...old, ...project }));
      }
      void qc.invalidateQueries({ queryKey: ["projects"] });
    },
  });
}

export function useCreateProject() {
  return useProjectWrite((body: CreateProjectBody) => call(api.POST("/api/v1/projects", { body })));
}

/** PATCH with If-Match: a stale version answers 412 VERSION_CONFLICT (Ch.20.4). */
export function useUpdateProject(projectId: string) {
  return useProjectWrite(({ version, body }: { version: number; body: UpdateProjectBody }) =>
    call(api.PATCH("/api/v1/projects/{projectId}", {
      params: { path: { projectId }, header: { "If-Match": `"${version}"` } },
      body,
    })));
}

export function useArchiveProject(projectId: string) {
  return useProjectWrite((archive: boolean) => call(archive
    ? api.POST("/api/v1/projects/{projectId}/archive", { params: { path: { projectId } } })
    : api.POST("/api/v1/projects/{projectId}/unarchive", { params: { path: { projectId } } })));
}

export function useDeleteProject(projectId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (confirmName: string) => call(api.DELETE("/api/v1/projects/{projectId}", {
      params: { path: { projectId } }, body: { confirmName },
    })),
    onSuccess: () => {
      qc.removeQueries({ queryKey: keys.project(projectId) });
      void qc.invalidateQueries({ queryKey: ["projects"] });
    },
  });
}

export const ROLE_LABEL: Record<string, string> = { OWNER: "Owner", EDITOR: "Editor", VIEWER: "Viewer" };

export function canEdit(project: Project | undefined): boolean {
  return project?.status === "ACTIVE" && (project.role === "OWNER" || project.role === "EDITOR");
}
