/**
 * Headers for a request the web app forwards to the API (D102). When the web app runs on a platform such as Vercel,
 * the API sees the platform's address instead of the visitor's, so the visitor's address is passed on with a shared
 * secret the API checks (backend TrustedProxyFilter). Headers of the same names sent by the browser are always
 * removed, so a client can never choose the address its rate limits are counted against.
 */
export const SECRET_HEADER = "x-rw-proxy-secret";
export const CLIENT_IP_HEADER = "x-rw-client-ip";

const IP_LITERAL = /^(?:\d{1,3}(?:\.\d{1,3}){3}|[0-9a-f:.]{2,45})$/i;

/** The visitor's address as the hosting platform reports it (Vercel sets x-real-ip and x-forwarded-for). */
export function clientIp(incoming: Headers): string | null {
  const candidates = [incoming.get("x-real-ip"), incoming.get("x-forwarded-for")?.split(",")[0]];
  for (const raw of candidates) {
    const ip = raw?.trim();
    if (ip && IP_LITERAL.test(ip) && (ip.includes(".") || ip.includes(":"))) return ip;
  }
  return null;
}

export function apiRequestHeaders(incoming: Headers, secret: string | undefined): Headers {
  const headers = new Headers(incoming);
  headers.delete(SECRET_HEADER);
  headers.delete(CLIENT_IP_HEADER);
  const ip = clientIp(incoming);
  if (secret && ip) {
    headers.set(SECRET_HEADER, secret);
    headers.set(CLIENT_IP_HEADER, ip);
  }
  return headers;
}
