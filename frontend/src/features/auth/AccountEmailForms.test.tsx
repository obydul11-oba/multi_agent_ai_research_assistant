import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { json, route, seen } from "../../../test/fetch";
import { nav } from "../../../test/navigation";
import { renderWithClient } from "../../../test/render";
import { ForgotPasswordForm, ResetPasswordForm, VerifyEmail } from "./AccountEmailForms";
import { LoginForm } from "./LoginForm";
import { RegisterForm } from "./RegisterForm";

vi.mock("next/navigation", async () => (await import("../../../test/navigation")).navigationMock());

const ANON = { "GET /api/v1/auth/me": () => json(401, { code: "UNAUTHENTICATED" }) };

describe("account emails (Ch.25.1)", () => {
  it("confirms the address once from the link", async () => {
    nav.search = new URLSearchParams("token=abc");
    route({ ...ANON, "POST /api/v1/auth/verify-email": () => new Response(null, { status: 204 }) });
    renderWithClient(<VerifyEmail />);
    expect(await screen.findByText("Email address confirmed")).toBeInTheDocument();
    expect(seen.filter((s) => s.path === "/api/v1/auth/verify-email")).toHaveLength(1);
    expect(seen.find((s) => s.path === "/api/v1/auth/verify-email")?.body).toEqual({ token: "abc" });
  });

  it("explains a used or expired link", async () => {
    nav.search = new URLSearchParams("token=old");
    route({ ...ANON, "POST /api/v1/auth/verify-email": () => json(400, { code: "TOKEN_INVALID" }) });
    renderWithClient(<VerifyEmail />);
    expect(await screen.findByRole("alert")).toHaveTextContent("invalid, already used or expired");
  });

  it("asks for a reset link with the same answer for every address", async () => {
    route({ ...ANON, "POST /api/v1/auth/password-reset": () => new Response(null, { status: 202 }) });
    renderWithClient(<ForgotPasswordForm />);
    await userEvent.type(screen.getByLabelText("Email"), "r@example.org");
    await userEvent.click(screen.getByRole("button", { name: "Send reset link" }));
    expect(await screen.findByText(/If an account uses this address/)).toBeInTheDocument();
    expect(seen.find((s) => s.path === "/api/v1/auth/password-reset")?.body).toEqual({ email: "r@example.org" });
  });

  it("sets the new password from the link after checking both fields match", async () => {
    nav.search = new URLSearchParams("token=t1");
    route({ ...ANON, "POST /api/v1/auth/password-reset/confirm": () => new Response(null, { status: 204 }) });
    renderWithClient(<ResetPasswordForm />);
    await userEvent.type(screen.getByLabelText(/^New password/), "a long new passphrase");
    await userEvent.type(screen.getByLabelText("Repeat the new password"), "a different one!!");
    await userEvent.click(screen.getByRole("button", { name: "Change password" }));
    expect(await screen.findByText("The passwords do not match")).toBeInTheDocument();
    await userEvent.clear(screen.getByLabelText("Repeat the new password"));
    await userEvent.type(screen.getByLabelText("Repeat the new password"), "a long new passphrase");
    await userEvent.click(screen.getByRole("button", { name: "Change password" }));
    expect(await screen.findByText("Your password was changed")).toBeInTheDocument();
    expect(seen.find((s) => s.path === "/api/v1/auth/password-reset/confirm")?.body)
      .toEqual({ token: "t1", newPassword: "a long new passphrase" });
  });

  it("offers a new confirmation link when sign-in needs a confirmed address", async () => {
    nav.search = new URLSearchParams();
    route({
      ...ANON,
      "POST /api/v1/auth/login": () => json(403, { code: "EMAIL_NOT_VERIFIED" }),
      "POST /api/v1/auth/verify-email/resend": () => new Response(null, { status: 202 }),
    });
    renderWithClient(<LoginForm />);
    await userEvent.type(screen.getByLabelText("Email"), "r@example.org");
    await userEvent.type(screen.getByLabelText("Password"), "correct horse battery staple");
    await userEvent.click(screen.getByRole("button", { name: "Sign in" }));
    expect(await screen.findByText("Confirm your email address first")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Send a new link" }));
    expect(await screen.findByText(/A new link is on its way\./)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Forgot your password?" })).toHaveAttribute("href", "/forgot-password");
  });

  it("stops after registration when the address must be confirmed first", async () => {
    route({
      ...ANON,
      "POST /api/v1/auth/register": () => json(201, { id: "u1", email: "r@example.org", displayName: "Rima",
        emailVerified: false, verificationRequired: true }),
    });
    renderWithClient(<RegisterForm />);
    await userEvent.type(screen.getByLabelText("Name"), "Rima");
    await userEvent.type(screen.getByLabelText("Email"), "r@example.org");
    await userEvent.type(screen.getByLabelText(/^Password/), "correct horse battery staple");
    await userEvent.click(screen.getByRole("button", { name: "Create account" }));
    expect(await screen.findByText("Check your email")).toBeInTheDocument();
    await waitFor(() => expect(seen.filter((s) => s.path === "/api/v1/auth/login")).toHaveLength(0));
    expect(nav.replace).not.toHaveBeenCalled();
  });
});
