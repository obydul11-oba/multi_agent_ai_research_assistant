import { describe, expect, it } from "vitest";
import { apiRequestHeaders, CLIENT_IP_HEADER, clientIp, SECRET_HEADER } from "./apiHeaders";

describe("apiRequestHeaders", () => {
  it("passes the visitor's address with the secret", () => {
    const h = apiRequestHeaders(new Headers({ "x-forwarded-for": "203.0.113.7, 10.0.0.1", cookie: "rw_session=x" }), "s3cret");
    expect(h.get(CLIENT_IP_HEADER)).toBe("203.0.113.7");
    expect(h.get(SECRET_HEADER)).toBe("s3cret");
    expect(h.get("cookie")).toBe("rw_session=x");
  });

  it("prefers x-real-ip and accepts IPv6", () => {
    expect(clientIp(new Headers({ "x-real-ip": "2001:db8::1", "x-forwarded-for": "203.0.113.7" }))).toBe("2001:db8::1");
  });

  it("never forwards headers a browser sent itself", () => {
    const forged = new Headers({ [SECRET_HEADER]: "guess", [CLIENT_IP_HEADER]: "198.51.100.1", "x-real-ip": "203.0.113.7" });
    const without = apiRequestHeaders(forged, undefined);
    expect(without.has(SECRET_HEADER)).toBe(false);
    expect(without.has(CLIENT_IP_HEADER)).toBe(false);
    expect(apiRequestHeaders(forged, "s3cret").get(CLIENT_IP_HEADER)).toBe("203.0.113.7");
  });

  it("sends nothing when the platform gives no usable address", () => {
    const h = apiRequestHeaders(new Headers({ "x-forwarded-for": "unknown" }), "s3cret");
    expect(h.has(SECRET_HEADER)).toBe(false);
  });
});
