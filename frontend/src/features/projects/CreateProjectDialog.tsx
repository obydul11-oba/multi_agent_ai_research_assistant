"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import { useRouter } from "next/navigation";
import { type ReactNode, useState } from "react";
import { useForm } from "react-hook-form";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { Dialog } from "@/components/ui/Dialog";
import { TextArea, TextField } from "@/components/ui/Field";
import { applyApiError } from "@/lib/forms";
import { useCreateProject } from "./api";
import { PROJECT_FIELDS, projectSchema, type ProjectValues } from "./schemas";

export function CreateProjectButton({ label = "New project", className }: { label?: ReactNode; className?: string }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      <Button className={className} onClick={() => setOpen(true)}>{label}</Button>
      {open && <CreateProjectDialog open={open} onOpenChange={setOpen} />}
    </>
  );
}

function CreateProjectDialog({ open, onOpenChange }: { open: boolean; onOpenChange: (o: boolean) => void }) {
  const router = useRouter();
  const create = useCreateProject();
  const [formError, setFormError] = useState<string | null>(null);
  const { register, handleSubmit, setError, formState: { errors } } = useForm<ProjectValues>({
    resolver: zodResolver(projectSchema),
    defaultValues: { name: "", researchTopic: "", researchDomain: "", description: "" },
  });

  const onSubmit = handleSubmit(async (v) => {
    setFormError(null);
    try {
      const p = await create.mutateAsync({
        name: v.name,
        researchTopic: v.researchTopic || undefined,
        researchDomain: v.researchDomain || undefined,
        description: v.description || undefined,
      });
      onOpenChange(false);
      router.push(`/projects/${p.id}`);
    } catch (e) {
      setFormError(applyApiError(e, setError, PROJECT_FIELDS));
    }
  });

  return (
    <Dialog open={open} onOpenChange={onOpenChange} title="New project"
            description="A project holds your papers, findings and agent runs for one research question.">
      <form onSubmit={onSubmit} noValidate className="space-y-4">
        {formError && <Alert tone="error" title="Could not create the project">{formError}</Alert>}
        <TextField label="Name" error={errors.name?.message} {...register("name")} />
        <TextArea label="Research topic" hint="Agents use it as context. Optional."
                  error={errors.researchTopic?.message} {...register("researchTopic")} />
        <TextField label="Research domain" hint="For example: computer vision. Optional."
                   error={errors.researchDomain?.message} {...register("researchDomain")} />
        <div className="flex justify-end gap-2">
          <Button variant="secondary" onClick={() => onOpenChange(false)}>Cancel</Button>
          <Button type="submit" busy={create.isPending}>Create project</Button>
        </div>
      </form>
    </Dialog>
  );
}
