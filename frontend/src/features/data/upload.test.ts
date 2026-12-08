import { describe, expect, it, vi } from "vitest";
import { json, route, seen } from "../../../test/fetch";
import { ApiError } from "@/lib/api-client/client";
import { sha256Hex } from "@/features/documents/upload";
import { dataUploadError, precheckCsv, uploadCsv } from "./upload";

const csv = (name = "trial.csv") => new File(["a,b\n1,2\n"], name, { type: "text/csv" });

describe("CSV upload", () => {
  it("refuses other files, empty and oversized ones before asking the server", () => {
    expect(precheckCsv(new File(["x"], "t.xlsx"))).toMatch(/Only CSV/);
    expect(precheckCsv(new File([], "e.csv"))).toMatch(/empty/);
    const big = csv();
    Object.defineProperty(big, "size", { value: 11 * 1024 * 1024 });
    expect(precheckCsv(big)).toMatch(/10 MB/);
    expect(precheckCsv(csv())).toBeNull();
  });

  it("registers, PUTs as text/csv and completes with the profile", async () => {
    route({
      "POST /api/v1/projects/p1/data-files": () => json(201, {
        dataFile: { dataFileId: "f1", status: "PENDING" }, upload: { url: "http://storage.test/k", method: "PUT" } }),
      "POST /api/v1/projects/p1/data-files/f1/complete": () => json(200, { dataFileId: "f1", status: "READY", rowCount: 1 }),
    });
    const put = vi.fn(async () => new Response(null, { status: 200 }));
    const file = csv();
    const result = await uploadCsv("p1", file, () => {}, put as unknown as typeof fetch);
    expect(result.file?.rowCount).toBe(1);
    expect(seen[0].body).toEqual({ filename: "trial.csv", sizeBytes: file.size, mimeType: "text/csv", sha256: await sha256Hex(file) });
    expect(put).toHaveBeenCalledWith("http://storage.test/k",
      expect.objectContaining({ headers: { "Content-Type": "text/csv" }, body: file }));
  });

  it("explains duplicates and rejected files", () => {
    expect(dataUploadError(new ApiError(409, "DUPLICATE_DATA_FILE", "x"))).toMatch(/already in the project/);
    expect(dataUploadError(new ApiError(422, "FILE_REJECTED", "Row 2 has 3 values; the header has 2")))
      .toBe("Row 2 has 3 values; the header has 2");
  });
});
