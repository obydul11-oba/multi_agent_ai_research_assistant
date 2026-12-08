import { Suspense } from "react";
import { Loading } from "@/components/ui/Status";
import { ProjectLayout } from "@/features/projects/ProjectLayout";

export default function Layout({ children }: { children: React.ReactNode }) {
  return (
    <Suspense fallback={<Loading />}>
      <ProjectLayout>{children}</ProjectLayout>
    </Suspense>
  );
}
