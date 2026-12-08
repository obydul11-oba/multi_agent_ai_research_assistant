/**
 * Typed client of the public API (blueprint Ch.20), generated from contracts/openapi/public.yaml (Ch.21.5).
 *
 * - Same-origin requests: the session cookie travels on its own; Next.js proxies /api/* to the Core.
 * - State-changing calls carry the CSRF token from login or GET /auth/me (Ch.20.1).
 * - Errors are RFC 9457 problem details; `call` turns them into an `ApiError` with the stable code.
 */
import createClient, { type Middleware } from "openapi-fetch";
import type { paths } from "./schema";

const SAFE = new Set(["GET", "HEAD", "OPTIONS"]);
let csrfToken: string | null = null;
const unauthenticatedListeners = new Set<() => void>();

export function setCsrfToken(token: string | null | undefined): void {
  csrfToken = token ?? null;
}

export function getCsrfToken(): string | null {
  return csrfToken;
}

/** Called whenever the API answers 401: the session is gone (expired, logged out elsewhere). */
export function onUnauthenticated(listener: () => void): () => void {
  unauthenticatedListeners.add(listener);
  return () => unauthenticatedListeners.delete(listener);
}

export const csrfMiddleware: Middleware = {
  onRequest({ request }) {
    if (!SAFE.has(request.method) && csrfToken) {
      request.headers.set("X-CSRF-Token", csrfToken);
    }
    return request;
  },
  onResponse({ response }) {
    if (response.status === 401) {
      unauthenticatedListeners.forEach((l) => l());
    }
    return response;
  },
};

export function makeApi(baseUrl = "", fetchImpl?: typeof fetch) {
  const client = createClient<paths>({
    baseUrl,
    credentials: "same-origin",
    ...(fetchImpl ? { fetch: fetchImpl } : {}),
  });
  client.use(csrfMiddleware);
  return client;
}

/** In the browser: this origin (proxied to the API). On the server, for completeness: the API itself. */
export const api = makeApi(typeof window === "undefined"
  ? (process.env.API_ORIGIN ?? "http://localhost:8080") : window.location.origin);

export interface FieldError {
  field: string;
  message: string;
}

/** A problem-details answer from the API (Ch.20.1, Ch.20.2). */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly fieldErrors: FieldError[] = [],
    readonly retryAfterSeconds: number | null = null,
    readonly body: Record<string, unknown> = {},
  ) {
    super(message);
    this.name = "ApiError";
  }

  static from(response: Response, body: unknown): ApiError {
    const problem = (body && typeof body === "object" ? body : {}) as Record<string, unknown>;
    const errors = Array.isArray(problem.errors)
      ? (problem.errors as unknown[]).flatMap((e) =>
          e && typeof e === "object" && "field" in e && "message" in e
            ? [{ field: String((e as FieldError).field), message: String((e as FieldError).message) }]
            : [],
        )
      : [];
    const retry = Number(response.headers.get("Retry-After"));
    return new ApiError(
      response.status,
      typeof problem.code === "string" ? problem.code : fallbackCode(response.status),
      typeof problem.detail === "string" ? problem.detail : response.statusText || "Request failed",
      errors,
      Number.isFinite(retry) && retry > 0 ? retry : null,
      problem,
    );
  }
}

function fallbackCode(status: number): string {
  if (status === 401) return "UNAUTHENTICATED";
  if (status === 403) return "FORBIDDEN";
  if (status === 404) return "NOT_FOUND";
  if (status === 429) return "RATE_LIMITED";
  return status >= 500 ? "INTERNAL" : "REQUEST_FAILED";
}

type Result<T> = { data?: T; error?: unknown; response: Response };

/** Resolves to the response body, or throws an ApiError. A body-less success (204) resolves to undefined. */
export async function call<T>(request: Promise<Result<T>>): Promise<T> {
  let result: Result<T>;
  try {
    result = await request;
  } catch (e) {
    throw new ApiError(0, "NETWORK", e instanceof Error ? e.message : "The server could not be reached");
  }
  if (!result.response.ok) {
    throw ApiError.from(result.response, result.error);
  }
  return result.data as T;
}

/** A message fit to show a person, for any error thrown by `call`. */
export function describe(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 0) return "The server could not be reached. Check your connection and try again.";
    if (error.status === 429) {
      return error.retryAfterSeconds
        ? `Too many attempts. Try again in ${error.retryAfterSeconds} seconds.`
        : "Too many attempts. Try again later.";
    }
    if (error.code === "CSRF_INVALID") return "Your session was refreshed. Please try again.";
    return error.message;
  }
  return error instanceof Error ? error.message : "Something went wrong.";
}
