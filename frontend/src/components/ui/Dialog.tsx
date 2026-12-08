"use client";

import * as Radix from "@radix-ui/react-dialog";

/** Modal dialog on the headless Radix primitive: focus trap, Escape, labelled by its title (Ch.21, NFR-12). */
export function Dialog({ open, onOpenChange, title, description, children }: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description?: string;
  children: React.ReactNode;
}) {
  return (
    <Radix.Root open={open} onOpenChange={onOpenChange}>
      <Radix.Portal>
        <Radix.Overlay className="fixed inset-0 z-40 bg-slate-900/40" />
        <Radix.Content
          className="fixed top-1/2 left-1/2 z-50 w-[min(92vw,32rem)] -translate-x-1/2 -translate-y-1/2 rounded-lg
            bg-white p-6 shadow-xl focus:outline-none"
          {...(description ? {} : { "aria-describedby": undefined })}
        >
          <Radix.Title className="text-lg font-semibold text-slate-900">{title}</Radix.Title>
          {description && <Radix.Description className="mt-1 text-sm text-slate-600">{description}</Radix.Description>}
          <div className="mt-4">{children}</div>
          <Radix.Close
            className="absolute top-3 right-3 rounded p-1 text-slate-500 hover:bg-slate-100 focus-visible:outline-2
              focus-visible:outline-indigo-600"
            aria-label="Close"
          >
            <span aria-hidden>✕</span>
          </Radix.Close>
        </Radix.Content>
      </Radix.Portal>
    </Radix.Root>
  );
}
