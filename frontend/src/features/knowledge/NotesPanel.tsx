"use client";

import { useState } from "react";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { TextArea, TextField } from "@/components/ui/Field";
import { EmptyState, Loading } from "@/components/ui/Status";
import { describe } from "@/lib/api-client/client";
import type { Note } from "@/lib/api-client/types";
import { SafeMarkdown } from "@/lib/trust/SafeMarkdown";
import { type NoteBody, useCreateNote, useDeleteNote, useNotes, useUpdateNote } from "./api";

const EMPTY: NoteBody = { title: "", body: "", visibleToAgents: true };

/** Ch.20.11 notes: the person's own project notes, optionally readable by agents as context. */
export function NotesPanel({ projectId, editable }: { projectId: string; editable: boolean }) {
  const notes = useNotes(projectId);
  const create = useCreateNote(projectId);
  const [adding, setAdding] = useState(false);
  const items = notes.data?.pages.flatMap((p) => p.items ?? []) ?? [];
  return (
    <div className="space-y-4">
      {editable && (adding ? (
        <NoteForm title="New note" initial={EMPTY} busy={create.isPending} error={create.error}
                  onCancel={() => setAdding(false)}
                  onSave={(body) => create.mutate(body, { onSuccess: () => setAdding(false) })} />
      ) : <Button onClick={() => { create.reset(); setAdding(true); }}>Add a note</Button>)}
      {notes.isPending ? <Loading label="Loading notes…" />
        : notes.isError ? <Alert tone="error" title="Notes could not be loaded">{describe(notes.error)}</Alert>
        : items.length === 0 ? <EmptyState title="No notes yet">Notes keep your own observations next to the evidence.</EmptyState>
        : (
          <ul className="space-y-3" aria-label="Notes">
            {items.map((n) => <NoteCard key={n.noteId} projectId={projectId} note={n} editable={editable} />)}
          </ul>
        )}
      {notes.hasNextPage && (
        <Button variant="secondary" busy={notes.isFetchingNextPage} onClick={() => void notes.fetchNextPage()}>Load more</Button>
      )}
    </div>
  );
}

function NoteCard({ projectId, note: n, editable }: { projectId: string; note: Note; editable: boolean }) {
  const update = useUpdateNote(projectId);
  const remove = useDeleteNote(projectId);
  const [editing, setEditing] = useState(false);
  const [confirming, setConfirming] = useState(false);
  if (editing) {
    return (
      <li>
        <NoteForm title={`Edit “${n.title}”`} busy={update.isPending} error={update.error}
                  initial={{ title: n.title ?? "", body: n.body ?? "", visibleToAgents: !!n.visibleToAgents }}
                  onCancel={() => setEditing(false)}
                  onSave={(body) => update.mutate({ noteId: n.noteId!, ...body }, { onSuccess: () => setEditing(false) })} />
      </li>
    );
  }
  return (
    <li className="rounded-md border border-slate-200 bg-white p-3 text-sm">
      <div className="flex flex-wrap items-center gap-2">
        <h3 className="font-medium text-slate-900">{n.title}</h3>
        <span className="text-xs text-slate-600">
          {n.visibleToAgents ? "Agents can read this note" : "Private to people"}
        </span>
      </div>
      {n.body && <div className="mt-2"><SafeMarkdown text={n.body} /></div>}
      {n.updatedAt && <p className="mt-2 text-xs text-slate-500">Updated {new Date(n.updatedAt).toLocaleString()}</p>}
      {editable && (
        <div className="mt-2 flex gap-2">
          <Button variant="secondary" className="px-2 py-1 text-xs" onClick={() => { update.reset(); setEditing(true); }}>
            Edit
          </Button>
          {confirming ? (
            <>
              <Button variant="danger" className="px-2 py-1 text-xs" busy={remove.isPending}
                      onClick={() => remove.mutate(n.noteId!)}>Delete for good</Button>
              <Button variant="ghost" className="px-2 py-1 text-xs" onClick={() => setConfirming(false)}>Keep</Button>
            </>
          ) : (
            <Button variant="ghost" className="px-2 py-1 text-xs" onClick={() => setConfirming(true)}>Delete</Button>
          )}
        </div>
      )}
      {remove.isError && <p role="alert" className="mt-1 text-xs text-red-700">{describe(remove.error)}</p>}
    </li>
  );
}

function NoteForm({ title, initial, busy, error, onSave, onCancel }: {
  title: string; initial: NoteBody; busy: boolean; error: unknown;
  onSave: (body: NoteBody) => void; onCancel: () => void;
}) {
  const [v, setV] = useState(initial);
  const [problems, setProblems] = useState<Record<string, string>>({});
  return (
    <form className="space-y-3 rounded-md border border-slate-200 bg-slate-50 p-3" aria-label={title}
          onSubmit={(e) => {
            e.preventDefault();
            const p: Record<string, string> = {};
            if (!v.title.trim()) p.title = "Give the note a title.";
            else if (v.title.trim().length > 200) p.title = "Keep the title to 200 characters.";
            if (v.body.length > 20000) p.body = "Keep the note to 20,000 characters.";
            setProblems(p);
            if (Object.keys(p).length === 0) onSave({ ...v, title: v.title.trim() });
          }}>
      <p className="text-sm font-semibold">{title}</p>
      <TextField label="Title" value={v.title} maxLength={200} error={problems.title}
                 onChange={(e) => setV({ ...v, title: e.target.value })} />
      <TextArea label="Note" rows={5} value={v.body} maxLength={20000} error={problems.body}
                hint="Markdown is shown as formatted text; images are not loaded."
                onChange={(e) => setV({ ...v, body: e.target.value })} />
      <label className="flex items-center gap-2 text-sm">
        <input type="checkbox" checked={v.visibleToAgents} className="size-4 accent-indigo-700"
               onChange={(e) => setV({ ...v, visibleToAgents: e.target.checked })} />
        Agents may read this note as project context
      </label>
      {error ? <Alert tone="error" title="The note was not saved">{describe(error)}</Alert> : null}
      <div className="flex gap-2">
        <Button type="submit" busy={busy}>Save note</Button>
        <Button type="button" variant="ghost" onClick={onCancel}>Cancel</Button>
      </div>
    </form>
  );
}
