import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { json, route, seen } from "../../../test/fetch";
import { nav } from "../../../test/navigation";
import { renderWithClient } from "../../../test/render";
import { getCsrfToken } from "@/lib/api-client/client";
import { LoginForm } from "./LoginForm";

vi.mock("next/navigation", async () => (await import("../../../test/navigation")).navigationMock());

const ME = { id: "u1", email: "r@example.org", displayName: "Rima", csrfToken: "tok-me", preferences: {} };

describe("LoginForm", () => {
  beforeEach(() => {
    nav.search = new URLSearchParams("next=/projects/p1");
  });

  it("checks the fields before calling the API", async () => {
    route({ "GET /api/v1/auth/me": () => json(401, { code: "UNAUTHENTICATED" }) });
    renderWithClient(<LoginForm />);
    await userEvent.click(screen.getByRole("button", { name: "Sign in" }));
    expect(await screen.findByText("Enter your email address")).toBeInTheDocument();
    expect(screen.getByLabelText("Email")).toHaveAttribute("aria-invalid", "true");
    expect(seen.filter((s) => s.path === "/api/v1/auth/login")).toHaveLength(0);
  });

  it("shows a plain message for wrong credentials", async () => {
    route({
      "GET /api/v1/auth/me": () => json(401, { code: "UNAUTHENTICATED" }),
      "POST /api/v1/auth/login": () => json(401, { code: "BAD_CREDENTIALS", detail: "Bad credentials" }),
    });
    renderWithClient(<LoginForm />);
    await userEvent.type(screen.getByLabelText("Email"), "r@example.org");
    await userEvent.type(screen.getByLabelText("Password"), "wrong password here");
    await userEvent.click(screen.getByRole("button", { name: "Sign in" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("The email or password is incorrect.");
    expect(nav.replace).not.toHaveBeenCalled();
  });

  it("signs in, keeps the CSRF token and goes to the requested page", async () => {
    let signedIn = false;
    route({
      "GET /api/v1/auth/me": () => (signedIn ? json(200, ME) : json(401, { code: "UNAUTHENTICATED" })),
      "POST /api/v1/auth/login": () => {
        signedIn = true;
        return json(200, { id: "u1", displayName: "Rima", csrfToken: "tok-login" });
      },
    });
    renderWithClient(<LoginForm />);
    await userEvent.type(screen.getByLabelText("Email"), "r@example.org");
    await userEvent.type(screen.getByLabelText("Password"), "correct horse battery staple");
    await userEvent.click(screen.getByRole("button", { name: "Sign in" }));
    await waitFor(() => expect(nav.replace).toHaveBeenCalledWith("/projects/p1"));
    expect(seen.find((s) => s.path === "/api/v1/auth/login")?.body)
      .toEqual({ email: "r@example.org", password: "correct horse battery staple" });
    expect(getCsrfToken()).toBe("tok-me");
  });
});
