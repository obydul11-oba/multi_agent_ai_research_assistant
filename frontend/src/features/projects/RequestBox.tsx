"use client";

import { useRouter } from "next/navigation";
import { useState } from "react";
import { Button } from "@/components/ui/Button";
import { SelectField, TextArea } from "@/components/ui/Field";
import type { Project } from "@/lib/api-client/types";
import { canEdit } from "./api";

/**
 * Dashboard request box (Ch.21.2 #2): pick a project, describe the task, and continue on its Ask screen with the text
 * filled in. Nothing is analysed or run until the person asks there.
 */
export function RequestBox({ projects }: { projects: Project[] }) {
  const router = useRouter();
  const writable = projects.filter(canEdit);
  const [projectId, setProjectId] = useState(writable[0]?.id ?? "");
  const [text, setText] = useState("");
  const [error, setError] = useState<string | null>(null);
  if (writable.length === 0) return null;
  return (
    <section aria-labelledby="request-heading" className="mb-10 rounded-lg border border-slate-200 bg-white p-4">
      <h2 id="request-heading" className="mb-3 text-lg font-semibold">What do you want to find out?</h2>
      <form className="grid gap-3 md:grid-cols-[14rem_minmax(0,1fr)]" onSubmit={(e) => {
        e.preventDefault();
        if (text.trim().length < 10) return setError("Describe the task in at least 10 characters.");
        router.push(`/projects/${projectId}/ask?q=${encodeURIComponent(text.trim())}`);
      }}>
        <SelectField label="Project" value={projectId} onChange={(e) => setProjectId(e.target.value)}>
          {writable.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
        </SelectField>
        <TextArea label="Request" rows={2} maxLength={4000} value={text} error={error ?? undefined}
                  onChange={(e) => setText(e.target.value)} />
        <div className="md:col-start-2">
          <Button type="submit">Find agents</Button>
        </div>
      </form>
    </section>
  );
}
