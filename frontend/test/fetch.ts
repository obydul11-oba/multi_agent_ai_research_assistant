type Handler = (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;

export interface Seen {
  method: string;
  path: string;
  headers: Headers;
  body: unknown;
}

const unrouted: Handler = async (input) => {
  throw new Error(`unexpected fetch: ${String(input instanceof Request ? input.url : input)}`);
};

export const fetchHandler: { current: Handler } = { current: unrouted };
export const seen: Seen[] = [];

export function resetFetch(): void {
  fetchHandler.current = unrouted;
  seen.length = 0;
}

export function json(status: number, body?: unknown, headers: Record<string, string> = {}): Response {
  const contentType = status >= 400 ? "application/problem+json" : "application/json";
  return new Response(body === undefined ? null : JSON.stringify(body),
                      { status, headers: { "Content-Type": contentType, ...headers } });
}

/** Routes "METHOD /path" (query ignored) to a response; records every request in `seen`. */
export function route(routes: Record<string, (req: Seen) => Response | Promise<Response>>): void {
  fetchHandler.current = async (input, init) => {
    const req = input instanceof Request ? input : new Request(input, init);
    const url = new URL(req.url);
    const text = await req.clone().text();
    const s: Seen = { method: req.method, path: url.pathname, headers: req.headers,
      body: text ? JSON.parse(text) : undefined };
    seen.push(s);
    const handler = routes[`${req.method} ${url.pathname}`];
    if (!handler) throw new Error(`no route for ${req.method} ${url.pathname}`);
    return handler(s);
  };
}
