"use client";

/**
 * Live progress of one execution (blueprint Ch.21.7, Ch.20.7): the SSE stream updates the query cache, so no
 * separate store is needed. The stream replays missed events after a reconnect (Last-Event-ID, sent by the browser),
 * and the full execution is refetched on (re)connect and when the run ends.
 */
import { useEffect } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { keys } from "../query";

export const TERMINAL = ["COMPLETED", "FAILED", "CANCELLED"] as const;

export interface StageEvent {
  name: string;
  done?: number;
  total?: number;
}

type EventSourceFactory = (url: string) => EventSource;

const defaultFactory: EventSourceFactory = (url) => new EventSource(url, { withCredentials: true });

export function useExecutionEvents(executionId?: string, open: EventSourceFactory = defaultFactory): void {
  const qc = useQueryClient();
  useEffect(() => {
    if (!executionId) return;
    const es = open(`/api/v1/executions/${executionId}/events`);
    const key = keys.execution(executionId);
    const data = (e: Event) => JSON.parse((e as MessageEvent).data as string) as Record<string, unknown>;

    es.addEventListener("execution.status", (e) => {
      const { status } = data(e) as { status?: string };
      if (!status) return;
      qc.setQueryData(key, (old: Record<string, unknown> | undefined) => (old ? { ...old, status } : old));
      if ((TERMINAL as readonly string[]).includes(status)) {
        es.close(); // stop the browser's automatic reconnect
        void qc.invalidateQueries({ queryKey: key }); // fetch the full result
      }
    });
    es.addEventListener("execution.stage", (e) => qc.setQueryData(keys.stage(executionId), data(e) as unknown as StageEvent));
    es.addEventListener("execution.question", () => void qc.invalidateQueries({ queryKey: key }));
    es.onopen = () => void qc.invalidateQueries({ queryKey: key }); // resync after a gap
    return () => es.close();
  }, [executionId, open, qc]);
}
