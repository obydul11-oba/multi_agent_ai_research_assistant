"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { useParams, useRouter } from "next/navigation";
import { useState } from "react";
import { useForm } from "react-hook-form";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { Dialog } from "@/components/ui/Dialog";
import { TextArea, TextField } from "@/components/ui/Field";
import { Badge, Loading, PageHeader } from "@/components/ui/Status";
import { ApiError, describe } from "@/lib/api-client/client";
import type { Project } from "@/lib/api-client/types";
import { applyApiError } from "@/lib/forms";
import { canEdit, ROLE_LABEL, useArchiveProject, useDeleteProject, useProject, useUpdateProject } from "./api";
import { PROJECT_FIELDS, projectSchema, type ProjectValues } from "./schemas";

/** Screen 3 (Ch.21.2): overview, topic, archive. An archived project is read-only. */
export function ProjectOverview() {
  const { id } = useParams<{ id: string }>();
  const project = useProject(id);
  if (!project.data) return project.isPending ? <Loading /> : null; // the layout shows errors
  const p = project.data;
  return (
    <div className="max-w-3xl">
      <PageHeader title={p.name ?? "Project"}
                  description={<span className="flex gap-1"><Badge>{ROLE_LABEL[p.role ?? ""] ?? p.role}</Badge>
                    {p.status === "ARCHIVED" && <Badge tone="warning">Archived</Badge>}</span>} />
      {p.status === "ARCHIVED" && (
        <div className="mb-6">
          <Alert tone="warning" title="This project is archived">
            It is read-only: nothing can be uploaded, run or changed until an owner restores it.
          </Alert>
        </div>
      )}
      <Counts project={p} />
      <section aria-labelledby="details" className="mt-8">
        <h2 id="details" className="mb-3 text-lg font-semibold">Details</h2>
        {canEdit(p) ? <EditForm key={p.id} project={p} /> : <ReadOnlyDetails project={p} />}
      </section>
      {p.role === "OWNER" && <OwnerActions project={p} />}
    </div>
  );
}

function Counts({ project }: { project: Project }) {
  const c = project.counts ?? {};
  const items = [
    ["Documents", c.documents], ["Sources", c.sources], ["Approved findings", c.approvedFindings], ["Notes", c.notes],
  ] as const;
  return (
    <dl className="grid grid-cols-2 gap-3 sm:grid-cols-4">
      {items.map(([label, n]) => (
        <div key={label} className="rounded-lg border border-slate-200 bg-white p-3">
          <dt className="text-xs text-slate-600">{label}</dt>
          <dd className="text-xl font-semibold">{n ?? 0}</dd>
        </div>
      ))}
    </dl>
  );
}

function ReadOnlyDetails({ project }: { project: Project }) {
  const rows = [["Research topic", project.researchTopic], ["Research domain", project.researchDomain],
    ["Description", project.description]] as const;
  return (
    <dl className="space-y-3 text-sm">
      {rows.map(([k, v]) => (
        <div key={k}>
          <dt className="font-medium text-slate-800">{k}</dt>
          <dd className="whitespace-pre-wrap text-slate-700">{v || "—"}</dd>
        </div>
      ))}
    </dl>
  );
}

function EditForm({ project }: { project: Project }) {
  const update = useUpdateProject(project.id!);
  const [message, setMessage] = useState<{ tone: "error" | "success" | "warning"; text: string } | null>(null);
  const { register, handleSubmit, setError, reset, formState: { errors, isDirty } } = useForm<ProjectValues>({
    resolver: zodResolver(projectSchema),
    defaultValues: {
      name: project.name ?? "", researchTopic: project.researchTopic ?? "",
      researchDomain: project.researchDomain ?? "", description: project.description ?? "",
    },
  });

  const onSubmit = handleSubmit(async (v) => {
    setMessage(null);
    try {
      const saved = await update.mutateAsync({ version: project.version ?? 0, body: v });
      reset({ name: saved.name ?? "", researchTopic: saved.researchTopic ?? "",
        researchDomain: saved.researchDomain ?? "", description: saved.description ?? "" });
      setMessage({ tone: "success", text: "Saved." });
    } catch (e) {
      if (e instanceof ApiError && e.code === "VERSION_CONFLICT") {
        setMessage({ tone: "warning", text: "Someone else changed this project. Reload the page to see their "
          + "version, then make your change again." });
        return;
      }
      const text = applyApiError(e, setError, PROJECT_FIELDS);
      if (text) setMessage({ tone: "error", text });
    }
  });

  return (
    <form onSubmit={onSubmit} noValidate className="space-y-4">
      {message && <Alert tone={message.tone} title={message.tone === "success" ? "Saved" : undefined}>
        {message.tone === "success" ? null : message.text}</Alert>}
      <TextField label="Name" error={errors.name?.message} {...register("name")} />
      <TextArea label="Research topic" rows={3} error={errors.researchTopic?.message} {...register("researchTopic")} />
      <TextField label="Research domain" error={errors.researchDomain?.message} {...register("researchDomain")} />
      <TextArea label="Description" rows={4} error={errors.description?.message} {...register("description")} />
      <Button type="submit" busy={update.isPending} disabled={!isDirty}>Save changes</Button>
    </form>
  );
}

function OwnerActions({ project }: { project: Project }) {
  const archive = useArchiveProject(project.id!);
  const [error, setError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState(false);
  const archived = project.status === "ARCHIVED";
  return (
    <section aria-labelledby="owner" className="mt-10 rounded-lg border border-slate-200 bg-white p-4">
      <h2 id="owner" className="text-lg font-semibold">Owner actions</h2>
      {error && <div className="mt-3"><Alert tone="error">{error}</Alert></div>}
      <div className="mt-3 flex flex-wrap gap-2">
        <Button variant="secondary" busy={archive.isPending} onClick={() => {
          setError(null);
          archive.mutate(!archived, {
            onError: (e) => setError(e instanceof ApiError && e.code === "ACTIVE_EXECUTIONS"
              ? "Agents are still running in this project. Wait for them to finish or cancel them first."
              : describe(e)),
          });
        }}>
          {archived ? "Restore project" : "Archive project"}
        </Button>
        <Button variant="danger" onClick={() => setDeleting(true)}>Delete project</Button>
      </div>
      {deleting && <DeleteDialog project={project} onClose={() => setDeleting(false)} />}
    </section>
  );
}

function DeleteDialog({ project, onClose }: { project: Project; onClose: () => void }) {
  const router = useRouter();
  const del = useDeleteProject(project.id!);
  const [name, setName] = useState("");
  const [error, setError] = useState<string | null>(null);
  return (
    <Dialog open onOpenChange={(o) => !o && onClose()} title="Delete this project?"
            description="The project, its documents and findings can be recovered for 30 days, then they are removed permanently.">
      <form className="space-y-4" onSubmit={(e) => {
        e.preventDefault();
        setError(null);
        del.mutate(name, {
          onSuccess: () => router.replace(`/projects?deleted=${encodeURIComponent(project.name ?? "")}`),
          onError: (err) => setError(err instanceof ApiError && err.code === "CONFIRMATION_MISMATCH"
            ? "The name does not match." : err instanceof ApiError && err.code === "ACTIVE_EXECUTIONS"
              ? "Agents are still running in this project." : describe(err)),
        });
      }}>
        {error && <Alert tone="error">{error}</Alert>}
        <TextField label={`Type the project name (${project.name}) to confirm`} value={name}
                   onChange={(e) => setName(e.target.value)} autoComplete="off" />
        <div className="flex justify-end gap-2">
          <Button variant="secondary" onClick={onClose}>Cancel</Button>
          <Button type="submit" variant="danger" busy={del.isPending} disabled={name !== project.name}>
            Delete project
          </Button>
        </div>
      </form>
    </Dialog>
  );
}
