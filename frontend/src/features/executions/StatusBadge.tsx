import { statusLabel } from "./status";

const STYLE: Record<string, { icon: string; cls: string }> = {
  CREATED: { icon: "○", cls: "bg-slate-100 text-slate-800" },
  QUEUED: { icon: "○", cls: "bg-slate-100 text-slate-800" },
  RUNNING: { icon: "◐", cls: "bg-sky-100 text-sky-900" },
  WAITING_FOR_USER: { icon: "?", cls: "bg-amber-100 text-amber-900" },
  COMPLETED: { icon: "✓", cls: "bg-emerald-100 text-emerald-900" },
  FAILED: { icon: "✕", cls: "bg-red-100 text-red-900" },
  CANCELLED: { icon: "–", cls: "bg-slate-200 text-slate-800" },
};

/** Run status as text with an icon, never colour alone (Ch.21.8). */
export function StatusBadge({ status }: { status: string | undefined }) {
  const s = STYLE[status ?? ""] ?? STYLE.CREATED;
  return (
    <span className={`inline-flex items-center gap-1 rounded px-2 py-0.5 text-xs font-medium ${s.cls}`}>
      <span aria-hidden>{s.icon}</span>
      {statusLabel(status)}
    </span>
  );
}
