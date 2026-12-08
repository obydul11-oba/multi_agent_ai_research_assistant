import { describe, expect, it, vi } from "vitest";
import { ApiError } from "./api-client/client";
import { applyApiError, safeNext } from "./forms";

describe("forms", () => {
  it("accepts only same-site paths as the next page", () => {
    expect(safeNext("/projects/1?x=2")).toBe("/projects/1?x=2");
    expect(safeNext("//evil.example")).toBeNull();
    expect(safeNext("/\\evil.example")).toBeNull();
    expect(safeNext("https://evil.example")).toBeNull();
    expect(safeNext(null)).toBeNull();
  });

  it("puts field errors on their fields and returns the rest", () => {
    const setError = vi.fn();
    const err = new ApiError(400, "VALIDATION_FAILED", "Request validation failed", [
      { field: "name", message: "must not be blank" }, { field: "other", message: "bad" }]);
    expect(applyApiError(err, setError, ["name"])).toBe("Request validation failed");
    expect(setError).toHaveBeenCalledWith("name", { type: "server", message: "must not be blank" });
    expect(applyApiError(new ApiError(400, "VALIDATION_FAILED", "x", [{ field: "name", message: "m" }]),
      setError, ["name"])).toBeNull();
    expect(applyApiError(new ApiError(409, "PROJECT_LIMIT", "Too many projects"), setError, ["name"]))
      .toBe("Too many projects");
  });
});
