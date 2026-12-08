import type { Metadata } from "next";
import { Suspense } from "react";
import { Loading } from "@/components/ui/Status";
import { ForgotPasswordForm } from "@/features/auth/AccountEmailForms";

export const metadata: Metadata = { title: "Reset your password" };

export default function Page() {
  return (
    <Suspense fallback={<Loading />}>
      <ForgotPasswordForm />
    </Suspense>
  );
}
