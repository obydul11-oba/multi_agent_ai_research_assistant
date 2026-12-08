"use client";

import type { TimelineEvent } from "@/lib/api-client/types";
import { stageLabel, statusLabel } from "./status";

/** One stored event in words (Ch.20.12 event types). Agent-written text is labelled as such (Ch.21.8). */
export function describeEvent(e: TimelineEvent): { title: string; detail?: string } {
  const p = (e.payload ?? {}) as Record<string, unknown>;
  const s = (k: string) => (typeof p[k] === "string" ? (p[k] as string) : undefined);
  const n = (k: string) => (typeof p[k] === "number" ? (p[k] as number) : undefined);
  switch (e.type) {
    case "execution.status":
      return { title: statusLabel(s("status")), detail: s("errorCode") };
    case "execution.stage": {
      const done = n("done") ?? n("documentsDone");
      const total = n("total") ?? n("documentsTotal");
      const attempt = n("attempt");
      return {
        title: stageLabel(s("name")),
        detail: done !== undefined && total !== undefined ? `${done} of ${total}`
          : attempt !== undefined ? `Attempt ${attempt}` : undefined,
      };
    }
    case "execution.tool":
      return { title: `Tool: ${s("tool") ?? "unknown"}`, detail: s("outcome") ? outcome(s("outcome")!) : undefined };
    case "execution.question":
      return { title: "The agent asked a question", detail: s("question") };
    case "execution.error":
      return { title: `Error: ${s("code") ?? "unknown"}`, detail: s("message") };
    case "handoff.proposed":
      return {
        title: `Proposed a follow-up${s("suggestedAgentId") ? ` with ${s("suggestedAgentId")}` : ""}`,
        detail: s("reason") ? `Agent-generated reason: ${s("reason")}` : undefined,
      };
    default:
      return { title: e.type ?? "Event" };
  }
}

function outcome(o: string): string {
  return o === "OK" ? "Succeeded" : o.charAt(0) + o.slice(1).toLowerCase().replace(/_/g, " ");
}

const time = (iso?: string) =>
  iso ? new Date(iso).toLocaleTimeString(undefined, { hour: "2-digit", minute: "2-digit", second: "2-digit" }) : "";

/** Ch.21.4 ExecutionTimeline: what happened, in order. */
export function ExecutionTimeline({ events, truncated }: { events: TimelineEvent[]; truncated?: boolean }) {
  if (events.length === 0) return <p className="text-sm text-slate-600">No events yet.</p>;
  return (
    <>
      <ol className="space-y-2 border-l border-slate-200 pl-4" aria-label="Run timeline">
        {events.map((e) => {
          const d = describeEvent(e);
          return (
            <li key={e.seq} className="text-sm">
              <p className="font-medium text-slate-900">
                {d.title} <time className="ml-1 text-xs font-normal text-slate-500" dateTime={e.createdAt}>{time(e.createdAt)}</time>
              </p>
              {d.detail && <p className="break-words text-slate-700">{d.detail}</p>}
            </li>
          );
        })}
      </ol>
      {truncated && <p className="mt-2 text-xs text-slate-600">Only the first events are shown.</p>}
    </>
  );
}
