import { EmptyState, PageHeader } from "@/components/ui/Status";

/** A project section whose screen is not built yet (Ch.21.2 screens 4-11 arrive in U16 and U17). */
export function Planned({ title, purpose }: { title: string; purpose: string }) {
  return (
    <div className="max-w-3xl">
      <PageHeader title={title} description={purpose} />
      <EmptyState title="Not available yet">This part of the workspace is still being built.</EmptyState>
    </div>
  );
}
