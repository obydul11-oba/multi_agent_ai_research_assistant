import { describe as suite, expect, it, vi } from "vitest";
import { json, route, seen } from "../../../test/fetch";
import { api, ApiError, call, describe, onUnauthenticated, setCsrfToken } from "./client";

suite("api client", () => {
  it("sends the CSRF token on state-changing calls only", async () => {
    setCsrfToken("tok-1");
    route({
      "GET /api/v1/projects": () => json(200, { items: [], nextCursor: null }),
      "POST /api/v1/projects": () => json(201, { id: "p1", name: "X" }),
    });
    await call(api.GET("/api/v1/projects"));
    await call(api.POST("/api/v1/projects", { body: { name: "X" } }));
    expect(seen[0].headers.get("X-CSRF-Token")).toBeNull();
    expect(seen[1].headers.get("X-CSRF-Token")).toBe("tok-1");
    expect(seen[1].body).toEqual({ name: "X" });
    setCsrfToken(null);
  });

  it("turns problem details into an ApiError with code, field errors and Retry-After", async () => {
    route({
      "POST /api/v1/auth/register": () => json(400, {
        type: "urn:rw:error:VALIDATION_FAILED", status: 400, code: "VALIDATION_FAILED",
        detail: "password: size must be between 12 and 128",
        errors: [{ field: "password", message: "size must be between 12 and 128" }],
      }),
      "POST /api/v1/auth/login": () => json(429, { code: "RATE_LIMITED", detail: "Too many" }, { "Retry-After": "30" }),
    });
    const e1 = await call(api.POST("/api/v1/auth/register",
      { body: { email: "a@b.org", password: "short", displayName: "A" } })).catch((e) => e);
    expect(e1).toBeInstanceOf(ApiError);
    expect(e1).toMatchObject({ status: 400, code: "VALIDATION_FAILED",
      fieldErrors: [{ field: "password", message: "size must be between 12 and 128" }] });
    const e2 = await call(api.POST("/api/v1/auth/login", { body: { email: "a@b.org", password: "x" } }))
      .catch((e) => e);
    expect(e2).toMatchObject({ status: 429, code: "RATE_LIMITED", retryAfterSeconds: 30 });
    expect(describe(e2)).toBe("Too many attempts. Try again in 30 seconds.");
  });

  it("tells listeners when a call answers 401", async () => {
    const listener = vi.fn();
    const stop = onUnauthenticated(listener);
    route({ "GET /api/v1/agents": () => json(401, { code: "UNAUTHENTICATED", detail: "Sign in to continue" }) });
    await expect(call(api.GET("/api/v1/agents"))).rejects.toMatchObject({ code: "UNAUTHENTICATED" });
    expect(listener).toHaveBeenCalledTimes(1);
    stop();
  });

  it("reports a network failure and a 204 without a body", async () => {
    route({ "POST /api/v1/auth/logout": () => new Response(null, { status: 204 }) });
    await expect(call(api.POST("/api/v1/auth/logout"))).resolves.toBeUndefined();
    route({});
    const e = await call(api.GET("/api/v1/agents")).catch((x) => x);
    expect(e).toMatchObject({ status: 0, code: "NETWORK" });
    expect(describe(e)).toMatch(/could not be reached/);
  });
});
