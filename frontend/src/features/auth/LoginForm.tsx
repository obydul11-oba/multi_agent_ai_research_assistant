"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { useEffect, useState } from "react";
import { useForm } from "react-hook-form";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { TextField } from "@/components/ui/Field";
import { ApiError } from "@/lib/api-client/client";
import { applyApiError, safeNext } from "@/lib/forms";
import { useLogin, useMe, useResendVerification } from "./api";
import { AuthCard } from "./AuthCard";
import { loginSchema, type LoginValues } from "./schemas";

export function LoginForm() {
  const router = useRouter();
  const params = useSearchParams();
  const next = safeNext(params.get("next")) ?? "/dashboard";
  const me = useMe();
  const login = useLogin();
  const [formError, setFormError] = useState<string | null>(null);
  const [unverified, setUnverified] = useState<string | null>(null);
  const resend = useResendVerification();
  const { register, handleSubmit, setError, formState: { errors } } = useForm<LoginValues>({
    resolver: zodResolver(loginSchema),
  });

  useEffect(() => {
    if (me.data) router.replace(next);
  }, [me.data, next, router]);

  const onSubmit = handleSubmit(async (values) => {
    setFormError(null);
    setUnverified(null);
    try {
      await login.mutateAsync(values);
      router.replace(next);
    } catch (e) {
      if (e instanceof ApiError && e.code === "EMAIL_NOT_VERIFIED") {
        setUnverified(values.email);
        return;
      }
      setFormError(e instanceof ApiError && e.code === "BAD_CREDENTIALS"
        ? "The email or password is incorrect."
        : applyApiError(e, setError, ["email", "password"]));
    }
  });

  return (
    <AuthCard title="Sign in" footer={<>New here? <Link className="font-medium text-indigo-800 underline" href="/register">Create an account</Link></>}>
      <form onSubmit={onSubmit} noValidate className="space-y-4">
        {params.get("reason") === "expired" && !formError && (
          <Alert tone="info" title="Your session ended">Sign in again to continue.</Alert>
        )}
        {formError && <Alert tone="error" title="Could not sign in">{formError}</Alert>}
        {unverified && (
          <Alert tone="warning" title="Confirm your email address first">
            Open the link we sent to {unverified}.{" "}
            {resend.isSuccess ? "A new link is on its way." : (
              <button type="button" className="font-medium underline" disabled={resend.isPending}
                      onClick={() => resend.mutate(unverified)}>Send a new link</button>
            )}
          </Alert>
        )}
        <TextField label="Email" type="email" autoComplete="email" error={errors.email?.message}
                   {...register("email")} />
        <TextField label="Password" type="password" autoComplete="current-password"
                   error={errors.password?.message} {...register("password")} />
        <Button type="submit" busy={login.isPending} className="w-full">Sign in</Button>
        <p className="text-center text-sm">
          <Link className="text-indigo-800 underline" href="/forgot-password">Forgot your password?</Link>
        </p>
      </form>
    </AuthCard>
  );
}
