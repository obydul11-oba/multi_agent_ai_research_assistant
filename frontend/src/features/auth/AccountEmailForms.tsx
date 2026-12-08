"use client";

import { zodResolver } from "@hookform/resolvers/zod";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { useForm } from "react-hook-form";
import { Alert } from "@/components/ui/Alert";
import { Button } from "@/components/ui/Button";
import { TextField } from "@/components/ui/Field";
import { Loading } from "@/components/ui/Status";
import { ApiError } from "@/lib/api-client/client";
import { applyApiError } from "@/lib/forms";
import { useConfirmPasswordReset, useRequestPasswordReset, useVerifyEmail } from "./api";
import { AuthCard } from "./AuthCard";
import { emailSchema, resetSchema, type EmailValues, type ResetValues } from "./schemas";

const SIGN_IN = <Link className="font-medium text-indigo-800 underline" href="/login">Back to sign in</Link>;
const INVALID = "This link is invalid, already used or expired.";

/** /verify-email?token=…: confirms the address once, on arrival (Ch.25.1). */
export function VerifyEmail() {
  const token = useSearchParams().get("token") ?? "";
  const verify = useVerifyEmail();
  const sent = useRef(false);
  useEffect(() => {
    if (token && !sent.current) {
      sent.current = true;
      verify.mutate(token);
    }
  }, [token, verify]);

  return (
    <AuthCard title="Confirm your email" footer={SIGN_IN}>
      {!token || verify.isError ? (
        <Alert tone="error" title="Could not confirm the address">
          {!token || (verify.error instanceof ApiError && verify.error.code === "TOKEN_INVALID")
            ? `${INVALID} Sign in to ask for a new one.` : "Something went wrong. Try the link again."}
        </Alert>
      ) : verify.isSuccess ? (
        <Alert tone="success" title="Email address confirmed">
          You can now <Link className="font-medium underline" href="/login">sign in</Link>.
        </Alert>
      ) : <Loading />}
    </AuthCard>
  );
}

/** /forgot-password: asks for a reset link. Same message whether or not the address has an account. */
export function ForgotPasswordForm() {
  const request = useRequestPasswordReset();
  const [formError, setFormError] = useState<string | null>(null);
  const { register, handleSubmit, setError, formState: { errors } } = useForm<EmailValues>({
    resolver: zodResolver(emailSchema),
  });
  const onSubmit = handleSubmit(async ({ email }) => {
    setFormError(null);
    try {
      await request.mutateAsync(email);
    } catch (e) {
      setFormError(applyApiError(e, setError, ["email"]));
    }
  });

  return (
    <AuthCard title="Reset your password" footer={SIGN_IN}>
      {request.isSuccess ? (
        <p className="text-sm text-slate-700" role="status">
          If an account uses this address, we sent it a link to choose a new password. The link expires in 30
          minutes.
        </p>
      ) : (
        <form onSubmit={onSubmit} noValidate className="space-y-4">
          {formError && <Alert tone="error" title="Could not send the link">{formError}</Alert>}
          <TextField label="Email" type="email" autoComplete="email" error={errors.email?.message}
                     {...register("email")} />
          <Button type="submit" busy={request.isPending} className="w-full">Send reset link</Button>
        </form>
      )}
    </AuthCard>
  );
}

/** /reset-password?token=…: sets the new password; every session of the account ends. */
export function ResetPasswordForm() {
  const token = useSearchParams().get("token") ?? "";
  const confirm = useConfirmPasswordReset();
  const [formError, setFormError] = useState<string | null>(null);
  const { register, handleSubmit, setError, formState: { errors } } = useForm<ResetValues>({
    resolver: zodResolver(resetSchema),
  });
  const onSubmit = handleSubmit(async ({ password }) => {
    setFormError(null);
    try {
      await confirm.mutateAsync({ token, newPassword: password });
    } catch (e) {
      if (e instanceof ApiError && e.code === "TOKEN_INVALID") {
        setFormError(INVALID);
        return;
      }
      setFormError(applyApiError(e, setError, ["password"]));
    }
  });

  if (confirm.isSuccess) {
    return (
      <AuthCard title="Password changed" footer={SIGN_IN}>
        <Alert tone="success" title="Your password was changed">
          You were signed out everywhere. <Link className="font-medium underline" href="/login">Sign in</Link> with
          the new password.
        </Alert>
      </AuthCard>
    );
  }
  return (
    <AuthCard title="Choose a new password" footer={SIGN_IN}>
      <form onSubmit={onSubmit} noValidate className="space-y-4">
        {!token && <Alert tone="error" title="No reset link">{INVALID}</Alert>}
        {formError && (
          <Alert tone="error" title="Could not change the password">
            {formError}{formError === INVALID && <> <Link className="underline" href="/forgot-password">Ask for a new link</Link>.</>}
          </Alert>
        )}
        <TextField label="New password" type="password" autoComplete="new-password" hint="12 to 128 characters."
                   error={errors.password?.message} {...register("password")} />
        <TextField label="Repeat the new password" type="password" autoComplete="new-password"
                   error={errors.confirm?.message} {...register("confirm")} />
        <Button type="submit" busy={confirm.isPending} disabled={!token} className="w-full">Change password</Button>
      </form>
    </AuthCard>
  );
}
