import { type NextRequest, NextResponse } from "next/server";
import { apiRequestHeaders } from "@/lib/proxy/apiHeaders";

/**
 * Runs before the /api rewrite (next.config.ts): passes the visitor's address to the API when RW_PROXY_SECRET is set
 * (hosted on Vercel, D102) and always drops the X-RW-* headers a browser might send itself.
 */
export function proxy(request: NextRequest) {
  return NextResponse.next({ request: { headers: apiRequestHeaders(request.headers, process.env.RW_PROXY_SECRET) } });
}

export const config = { matcher: "/api/:path*" };
