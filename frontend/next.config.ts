import type { NextConfig } from "next";

/**
 * The browser talks only to this origin (blueprint Ch.20.1: session cookie, SameSite=Lax, CSRF header). /api/* is
 * proxied to the Core API, so the cookie is first-party and the SSE stream needs no CORS. In production the reverse
 * proxy does the same (U21).
 */
const API_ORIGIN = process.env.API_ORIGIN ?? "http://localhost:8080";

/**
 * Hosted without the Caddy proxy in front (Vercel, D102), the pages carry the Content-Security-Policy and HSTS
 * themselves: set S3_PUBLIC_ORIGIN (the storage host browsers upload to) for the production build. Behind Caddy
 * (infra/compose.prod.yaml) it stays unset and Caddy sets the same policy. Same policy and reason as
 * infra/caddy/Caddyfile ('unsafe-inline' scripts: A112).
 */
const S3_PUBLIC_ORIGIN = process.env.S3_PUBLIC_ORIGIN;
const STANDALONE_SECURITY = process.env.NODE_ENV === "production" && Boolean(S3_PUBLIC_ORIGIN);
const CSP = [
  "default-src 'self'",
  "script-src 'self' 'unsafe-inline'",
  "style-src 'self' 'unsafe-inline'",
  "img-src 'self' data: blob:",
  "font-src 'self'",
  `connect-src 'self' ${S3_PUBLIC_ORIGIN ?? ""}`.trim(),
  "frame-ancestors 'none'",
  "base-uri 'self'",
  "form-action 'self'",
  "object-src 'none'",
].join("; ");

const nextConfig: NextConfig = {
  cacheComponents: true,
  partialPrefetching: true,
  poweredByHeader: false,
  // The container image runs the standalone server (infra/docker/web.Dockerfile sets NEXT_OUTPUT).
  output: process.env.NEXT_OUTPUT === "standalone" ? "standalone" : undefined,
  turbopack: {
    rules: {
      "*.css": {
        loaders: ["@tailwindcss/turbopack"],
        as: "*.css",
      },
    },
  },
  /** Ch.25.1 headers for every page; CSP and HSTS here only when hosted without Caddy (see STANDALONE_SECURITY). */
  async headers() {
    return [{
      source: "/:path*",
      headers: [
        { key: "X-Content-Type-Options", value: "nosniff" },
        { key: "Referrer-Policy", value: "strict-origin-when-cross-origin" },
        { key: "X-Frame-Options", value: "DENY" },
        { key: "Permissions-Policy", value: "camera=(), microphone=(), geolocation=(), payment=()" },
        ...(STANDALONE_SECURITY ? [
          { key: "Content-Security-Policy", value: CSP },
          { key: "Strict-Transport-Security", value: "max-age=31536000; includeSubDomains" },
        ] : []),
      ],
    }];
  },
  async rewrites() {
    return [{ source: "/api/:path*", destination: `${API_ORIGIN}/api/:path*` }];
  },
};

export default nextConfig;
