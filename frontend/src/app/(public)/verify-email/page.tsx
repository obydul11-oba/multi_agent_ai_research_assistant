import type { Metadata } from "next";
import { Suspense } from "react";
import { Loading } from "@/components/ui/Status";
import { VerifyEmail } from "@/features/auth/AccountEmailForms";

export const metadata: Metadata = { title: "Confirm your email" };

export default function Page() {
  return (
    <Suspense fallback={<Loading />}>
      <VerifyEmail />
    </Suspense>
  );
}
