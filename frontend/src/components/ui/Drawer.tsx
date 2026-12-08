"use client";

import * as Radix from "@radix-ui/react-dialog";

/** A side panel on the Radix dialog primitive: focus trap, Escape, labelled by its title. */
export function Drawer({ open, onOpenChange, title, children }: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  children: React.ReactNode;
}) {
  return (
    <Radix.Root open={open} onOpenChange={onOpenChange}>
      <Radix.Portal>
        <Radix.Overlay className="fixed inset-0 z-40 bg-slate-900/30" />
        <Radix.Content aria-describedby={undefined}
          className="fixed top-0 right-0 z-50 h-full w-[min(100vw,34rem)] overflow-y-auto bg-white p-6 shadow-xl focus:outline-none">
          <Radix.Title className="pr-8 text-lg font-semibold text-slate-900">{title}</Radix.Title>
          <div className="mt-4">{children}</div>
          <Radix.Close aria-label="Close"
            className="absolute top-4 right-4 rounded p-1 text-slate-500 hover:bg-slate-100 focus-visible:outline-2 focus-visible:outline-indigo-600">
            <span aria-hidden>✕</span>
          </Radix.Close>
        </Radix.Content>
      </Radix.Portal>
    </Radix.Root>
  );
}
