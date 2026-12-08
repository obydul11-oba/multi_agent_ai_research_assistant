import { describe, expect, it, vi } from "vitest";
import { json, route, seen } from "../../../test/fetch";
import { precheck, sha256Hex, uploadError, uploadPdf, type UploadStep } from "./upload";
import { ApiError } from "@/lib/api-client/client";

const pdf = (name = "paper.pdf", bytes = "%PDF-1.7 test") => new File([bytes], name, { type: "application/pdf" });

describe("upload", () => {
  it("hashes the bytes with SHA-256", async () => {
    expect(await sha256Hex(new Blob(["abc"])))
      .toBe("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  });

  it("refuses non-PDF, empty and oversized files before asking the server", () => {
    expect(precheck(new File(["x"], "notes.txt", { type: "text/plain" }))).toMatch(/Only PDF/);
    expect(precheck(new File([], "empty.pdf", { type: "application/pdf" }))).toMatch(/empty/);
    const big = pdf();
    Object.defineProperty(big, "size", { value: 51 * 1024 * 1024 });
    expect(precheck(big)).toMatch(/50 MB/);
    expect(precheck(pdf())).toBeNull();
  });

  it("registers, PUTs the bytes to storage, then completes", async () => {
    route({
      "POST /api/v1/projects/p1/documents": () => json(201, {
        documentId: "d1", versionNo: 1, upload: { url: "http://storage.test/b/k?sig=1", method: "PUT", expiresInSeconds: 900 },
      }),
      "POST /api/v1/projects/p1/documents/d1/complete": () => json(202, { documentId: "d1", status: "UPLOADED", versionNo: 1 }),
    });
    const put = vi.fn(async () => new Response(null, { status: 200 }));
    const steps: UploadStep[] = [];
    const file = pdf();
    const result = await uploadPdf("p1", file, (s) => steps.push(s), put as unknown as typeof fetch);
    expect(result).toEqual({ documentId: "d1" });
    expect(steps).toEqual(["checking", "hashing", "registering", "uploading", "finishing", "done"]);
    expect(seen[0].body).toEqual({ filename: "paper.pdf", sizeBytes: file.size, mimeType: "application/pdf",
                                   sha256: await sha256Hex(file) });
    expect(put).toHaveBeenCalledWith("http://storage.test/b/k?sig=1",
      expect.objectContaining({ method: "PUT", body: file, headers: { "Content-Type": "application/pdf" } }));
  });

  it("stops when storage refuses the bytes, without completing", async () => {
    route({
      "POST /api/v1/projects/p1/documents": () => json(201, { documentId: "d1", upload: { url: "http://s/k", method: "PUT" } }),
    });
    const put = vi.fn(async () => new Response(null, { status: 403 }));
    const result = await uploadPdf("p1", pdf(), () => {}, put as unknown as typeof fetch);
    expect(result.error).toMatch(/HTTP 403/);
    expect(seen.map((s) => s.path)).toEqual(["/api/v1/projects/p1/documents"]);
  });

  it("explains a duplicate in words", () => {
    expect(uploadError(new ApiError(409, "DUPLICATE_DOCUMENT", "x"))).toBe("This file is already in the project.");
    expect(uploadError(new ApiError(413, "PAYLOAD_TOO_LARGE", "x"))).toMatch(/50 MB/);
  });
});
