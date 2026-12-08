import "@testing-library/jest-dom/vitest";
import { cleanup } from "@testing-library/react";
import { afterEach, vi } from "vitest";
import { fetchHandler, resetFetch } from "./fetch";

// The API client captures fetch when it is created: route every call through a handler each test can replace.
globalThis.fetch = ((input: RequestInfo | URL, init?: RequestInit) => fetchHandler.current(input, init)) as typeof fetch;

afterEach(() => {
  cleanup();
  resetFetch();
  vi.clearAllMocks();
});
