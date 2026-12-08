"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { useState } from "react";
import { useForm } from "react-hook-form";
import { z } from "zod";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { SelectField, TextField } from "@/components/ui/Field";
import { PageHeader } from "@/components/ui/Status";
import { useMe, useUpdateMe } from "@/features/auth/api";
import type { Me } from "@/lib/api-client/types";
import { PREFERENCES, type PreferenceKey } from "@/lib/api-client/types";
import { applyApiError } from "@/lib/forms";

const LABELS: Record<PreferenceKey, { label: string; hint: string; options: Record<string, string> }> = {
  citationStyle: { label: "Citation style", hint: "How references are formatted in results and exports.",
    options: { apa: "APA", ieee: "IEEE", harvard: "Harvard", mla: "MLA", chicago: "Chicago" } },
  languageLevel: { label: "Language level", hint: "How technical agent answers should be.",
    options: { simple: "Simple", standard: "Standard", expert: "Expert" } },
  answerLength: { label: "Answer length", hint: "How long agent summaries should be.",
    options: { short: "Short", medium: "Medium", long: "Long" } },
};

const schema = z.object({
  displayName: z.string().trim().min(1, "Enter a name").max(100, "At most 100 characters"),
  citationStyle: z.string(),
  languageLevel: z.string(),
  answerLength: z.string(),
});
type Values = z.infer<typeof schema>;

/** Screen 12 (Ch.21.2): profile and preferences (PATCH /auth/me, known keys only). */
export function SettingsPage() {
  const me = useMe();
  return (
    <main id="main" className="mx-auto max-w-2xl px-6 py-8">
      <PageHeader title="Settings" description={me.data?.email} />
      {me.data && <SettingsForm key={me.data.id} me={me.data} />}
    </main>
  );
}

function SettingsForm({ me }: { me: Me }) {
  const update = useUpdateMe();
  const [message, setMessage] = useState<{ tone: "error" | "success"; text: string } | null>(null);
  const pref = (k: PreferenceKey) => (typeof me.preferences?.[k] === "string" ? (me.preferences[k] as string) : "");
  const { register, handleSubmit, setError, formState: { errors } } = useForm<Values>({
    resolver: zodResolver(schema),
    defaultValues: { displayName: me.displayName ?? "", citationStyle: pref("citationStyle"),
      languageLevel: pref("languageLevel"), answerLength: pref("answerLength") },
  });

  const onSubmit = handleSubmit(async (v) => {
    setMessage(null);
    const preferences: Record<string, string | null> = {};
    (Object.keys(PREFERENCES) as PreferenceKey[]).forEach((k) => { preferences[k] = v[k] || null; });
    try {
      await update.mutateAsync({ displayName: v.displayName, preferences });
      setMessage({ tone: "success", text: "Your settings were saved." });
    } catch (e) {
      const text = applyApiError(e, setError, ["displayName"]);
      if (text) setMessage({ tone: "error", text });
    }
  });

  return (
    <form onSubmit={onSubmit} noValidate className="space-y-6">
      {message && <Alert tone={message.tone}>{message.text}</Alert>}
      <section aria-labelledby="profile" className="space-y-4">
        <h2 id="profile" className="text-lg font-semibold">Profile</h2>
        <TextField label="Name" autoComplete="name" error={errors.displayName?.message} {...register("displayName")} />
      </section>
      <section aria-labelledby="prefs" className="space-y-4">
        <h2 id="prefs" className="text-lg font-semibold">Preferences</h2>
        {(Object.keys(PREFERENCES) as PreferenceKey[]).map((k) => (
          <SelectField key={k} label={LABELS[k].label} hint={LABELS[k].hint} {...register(k)}>
            <option value="">Default</option>
            {PREFERENCES[k].map((v) => <option key={v} value={v}>{LABELS[k].options[v]}</option>)}
          </SelectField>
        ))}
      </section>
      <Button type="submit" busy={update.isPending}>Save settings</Button>
    </form>
  );
}
