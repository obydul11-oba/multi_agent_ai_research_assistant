"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useForm } from "react-hook-form";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { TextField } from "@/components/ui/Field";
import { ApiError } from "@/lib/api-client/client";
import { applyApiError } from "@/lib/forms";
import { useRegister } from "./api";
import { AuthCard } from "./AuthCard";
import { registerSchema, type RegisterValues } from "./schemas";

export function RegisterForm() {
  const router = useRouter();
  const registration = useRegister();
  const [formError, setFormError] = useState<string | null>(null);
  const [sentTo, setSentTo] = useState<string | null>(null);
  const { register, handleSubmit, setError, formState: { errors } } = useForm<RegisterValues>({
    resolver: zodResolver(registerSchema),
  });

  const onSubmit = handleSubmit(async (values) => {
    setFormError(null);
    try {
      const r = await registration.mutateAsync(values);
      if (r.verificationRequired) setSentTo(values.email);
      else router.replace("/dashboard");
    } catch (e) {
      if (e instanceof ApiError && e.code === "EMAIL_TAKEN") {
        setError("email", { type: "server", message: "An account with this email already exists." });
        return;
      }
      setFormError(applyApiError(e, setError, ["displayName", "email", "password"]));
    }
  });

  if (sentTo) {
    return (
      <AuthCard title="Check your email" footer={<Link className="font-medium text-indigo-800 underline" href="/login">Back to sign in</Link>}>
        <p className="text-sm text-slate-700" role="status">
          We sent a confirmation link to <strong>{sentTo}</strong>. Open it to finish creating your account, then
          sign in. The link expires in 24 hours.
        </p>
      </AuthCard>
    );
  }

  return (
    <AuthCard title="Create an account" footer={<>Already registered? <Link className="font-medium text-indigo-800 underline" href="/login">Sign in</Link></>}>
      <form onSubmit={onSubmit} noValidate className="space-y-4">
        {formError && <Alert tone="error" title="Could not create the account">{formError}</Alert>}
        <TextField label="Name" autoComplete="name" error={errors.displayName?.message} {...register("displayName")} />
        <TextField label="Email" type="email" autoComplete="email" error={errors.email?.message}
                   {...register("email")} />
        <TextField label="Password" type="password" autoComplete="new-password" hint="12 to 128 characters."
                   error={errors.password?.message} {...register("password")} />
        <Button type="submit" busy={registration.isPending} className="w-full">Create account</Button>
      </form>
    </AuthCard>
  );
}
