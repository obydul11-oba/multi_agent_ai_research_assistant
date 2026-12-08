import { vi } from "vitest";

/** State behind the mocked next/navigation (each test file mocks the module with these). */
export const nav = {
  replace: vi.fn(),
  push: vi.fn(),
  params: {} as Record<string, string>,
  search: new URLSearchParams(),
  pathname: "/",
};

export function navigationMock() {
  return {
    useRouter: () => ({ replace: nav.replace, push: nav.push, back: vi.fn(), refresh: vi.fn(), prefetch: vi.fn() }),
    useParams: () => nav.params,
    useSearchParams: () => nav.search,
    usePathname: () => nav.pathname,
  };
}
