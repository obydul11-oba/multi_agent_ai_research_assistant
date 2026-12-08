type Tone = "error" | "info" | "success" | "warning";

const TONES: Record<Tone, string> = {
  error: "border-red-300 bg-red-50 text-red-900",
  info: "border-sky-300 bg-sky-50 text-sky-900",
  success: "border-emerald-300 bg-emerald-50 text-emerald-900",
  warning: "border-amber-300 bg-amber-50 text-amber-900",
};

const LABELS: Record<Tone, string> = { error: "Error", info: "Note", success: "Done", warning: "Warning" };

/** Errors interrupt (role=alert); everything else is announced politely (role=status). Text, never colour alone. */
export function Alert({ tone = "info", title, children }: { tone?: Tone; title?: string; children?: React.ReactNode }) {
  return (
    <div role={tone === "error" ? "alert" : "status"} className={`rounded-md border px-4 py-3 text-sm ${TONES[tone]}`}>
      <p className="font-semibold">{title ?? LABELS[tone]}</p>
      {children && <div className="mt-1">{children}</div>}
    </div>
  );
}
