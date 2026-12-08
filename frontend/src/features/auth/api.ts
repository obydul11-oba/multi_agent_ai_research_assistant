"use client";

import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, ApiError, call, setCsrfToken } from "@/lib/api-client/client";
import type { Me } from "@/lib/api-client/types";
import { keys } from "@/lib/query";

/** The signed-in user, or null without a session. Also refreshes the CSRF token (GET /auth/me returns it). */
export async function fetchMe(): Promise<Me | null> {
  try {
    const me = await call(api.GET("/api/v1/auth/me"));
    setCsrfToken(me.csrfToken);
    return me;
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) {
      setCsrfToken(null);
      return null;
    }
    throw e;
  }
}

export function useMe() {
  return useQuery({ queryKey: keys.me, queryFn: fetchMe, staleTime: 5 * 60_000 });
}

export interface Credentials {
  email: string;
  password: string;
}

export function useLogin() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: Credentials) => {
      const r = await call(api.POST("/api/v1/auth/login", { body }));
      setCsrfToken(r.csrfToken);
      qc.clear(); // nothing cached for a previous user survives (Ch.21.6)
      qc.setQueryData(keys.me, await fetchMe());
      return r;
    },
  });
}

/**
 * Creates the account, then signs in with the same credentials (registration itself starts no session). When the
 * platform requires a confirmed address first (Ch.27.1 step 1), it stops after registration: the result says so.
 */
export function useRegister() {
  const login = useLogin();
  return useMutation({
    mutationFn: async (body: Credentials & { displayName: string }): Promise<{ verificationRequired: boolean }> => {
      const created = await call(api.POST("/api/v1/auth/register", { body }));
      if (created.verificationRequired && !created.emailVerified) return { verificationRequired: true };
      await login.mutateAsync({ email: body.email, password: body.password });
      return { verificationRequired: false };
    },
  });
}

/** Ch.25.1: confirms the address from the emailed link's token. */
export function useVerifyEmail() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (token: string) => call(api.POST("/api/v1/auth/verify-email", { body: { token } })),
    onSuccess: () => qc.invalidateQueries({ queryKey: keys.me }),
  });
}

/** Sends a new confirmation link; the answer is the same whether or not the address has an account. */
export function useResendVerification() {
  return useMutation({
    mutationFn: (email: string) => call(api.POST("/api/v1/auth/verify-email/resend", { body: { email } })),
  });
}

/** Emails a single-use reset link; the answer is the same whether or not the address has an account. */
export function useRequestPasswordReset() {
  return useMutation({
    mutationFn: (email: string) => call(api.POST("/api/v1/auth/password-reset", { body: { email } })),
  });
}

/** Sets the new password; every earlier session of the account ends. */
export function useConfirmPasswordReset() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: { token: string; newPassword: string }) =>
      call(api.POST("/api/v1/auth/password-reset/confirm", { body })),
    onSuccess: () => {
      setCsrfToken(null);
      qc.clear();
      qc.setQueryData(keys.me, null);
    },
  });
}

export function useLogout() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async () => {
      try {
        await call(api.POST("/api/v1/auth/logout"));
      } finally {
        setCsrfToken(null);
        qc.clear();
        qc.setQueryData(keys.me, null);
      }
    },
  });
}

export function useUpdateMe() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: { displayName?: string; preferences?: Record<string, string | null> }) =>
      call(api.PATCH("/api/v1/auth/me", { body })),
    onSuccess: (me) => {
      setCsrfToken(me.csrfToken);
      qc.setQueryData(keys.me, me);
    },
  });
}
