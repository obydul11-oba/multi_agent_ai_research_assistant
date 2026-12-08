import type { NextConfig } from "next";

/**
 * The browser talks only to this origin (blueprint Ch.20.1: session cookie, SameSite=Lax, CSRF header). /api/* is
 * proxied to the Core API, so the cookie is first-party and the SSE stream needs no CORS. In production the reverse
 * proxy does the same (U21).
 */
const API_ORIGIN = process.env.API_ORIGIN ?? "http://localhost:8080";

const nextConfig: NextConfig = {
  cacheComponents: true,
  partialPrefetching: true,
  poweredByHeader: false,
  turbopack: {
    rules: {
      "*.css": {
        loaders: ["@tailwindcss/turbopack"],
        as: "*.css",
      },
    },
  },
  async rewrites() {
    return [{ source: "/api/:path*", destination: `${API_ORIGIN}/api/:path*` }];
  },
};

export default nextConfig;
