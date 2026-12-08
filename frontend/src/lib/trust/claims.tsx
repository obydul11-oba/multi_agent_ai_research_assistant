/**
 * Ch.21.8 / Ch.24.2 presentation rules: a claim's type is shown with text and an icon, never colour alone; UNVERIFIED
 * is visibly marked.
 */
export const CLAIM_TYPES = ["SUPPORTED", "INTERPRETATION", "HYPOTHESIS", "UNVERIFIED"] as const;
export type ClaimType = (typeof CLAIM_TYPES)[number];

const STYLE: Record<ClaimType, { icon: string; label: string; hint: string; cls: string }> = {
  SUPPORTED: { icon: "✓", label: "Supported", hint: "Stated by a cited passage",
               cls: "bg-emerald-100 text-emerald-900 border-emerald-300" },
  INTERPRETATION: { icon: "◇", label: "AI interpretation", hint: "The model's synthesis or inference",
                    cls: "bg-sky-100 text-sky-900 border-sky-300" },
  HYPOTHESIS: { icon: "?", label: "Hypothesis", hint: "A proposal to be tested",
                cls: "bg-violet-100 text-violet-900 border-violet-300" },
  UNVERIFIED: { icon: "⚠", label: "Unverified", hint: "Asserted without adequate evidence",
                cls: "bg-amber-100 text-amber-950 border-amber-400" },
};

export function claimStyle(type: string | undefined) {
  return STYLE[(type as ClaimType) ?? "UNVERIFIED"] ?? STYLE.UNVERIFIED;
}

export function ClaimTypeBadge({ type }: { type: string | undefined }) {
  const s = claimStyle(type);
  return (
    <span title={s.hint} className={`inline-flex shrink-0 items-center gap-1 rounded border px-2 py-0.5 text-xs font-medium ${s.cls}`}>
      <span aria-hidden>{s.icon}</span>
      {s.label}
    </span>
  );
}

const VERIFICATION: Record<string, { icon: string; label: string }> = {
  VERIFIED: { icon: "✓", label: "Verified" },
  UNVERIFIED: { icon: "?", label: "Not verified" },
  MISMATCH: { icon: "≠", label: "Metadata mismatch" },
  NOT_FOUND: { icon: "✕", label: "Not found in registries" },
  RETRACTED: { icon: "⚠", label: "Retracted" },
};

/** Citation verification (Ch.24.4) in words. */
export function VerificationBadge({ status }: { status: string | undefined }) {
  const v = VERIFICATION[status ?? ""] ?? { icon: "?", label: status ?? "Unknown" };
  const warn = status && status !== "VERIFIED";
  return (
    <span className={`inline-flex items-center gap-1 rounded px-2 py-0.5 text-xs font-medium ${warn
      ? "bg-amber-100 text-amber-950" : "bg-emerald-100 text-emerald-900"}`}>
      <span aria-hidden>{v.icon}</span>{v.label}
    </span>
  );
}

const VERDICT: Record<string, string> = {
  SUPPORTS: "The passage supports the claim",
  PARTIAL: "The passage partly supports the claim",
  NOT_ADDRESSED: "The passage does not address the claim",
  CONTRADICTS: "The passage contradicts the claim",
};

/** The entailment judge's verdict, shown as a check rather than a guarantee (Ch.24.3). */
export function verdictText(verdict: string | undefined): string | undefined {
  return verdict ? `${VERDICT[verdict] ?? verdict} (automatic check)` : undefined;
}
