import { api, ApiError, call } from "@/lib/api-client/client";
import type { DataFileRow } from "@/lib/api-client/types";
import { sha256Hex, type UploadStep } from "@/features/documents/upload";

export const MAX_DATA_BYTES = 10 * 1024 * 1024;
const CSV = "text/csv";

/** A reason the browser can see before asking the server, or null. */
export function precheckCsv(file: File): string | null {
  if (!file.name.toLowerCase().endsWith(".csv")) return "Only CSV files can be uploaded as data.";
  if (file.size === 0) return "The file is empty.";
  if (file.size > MAX_DATA_BYTES) return "The file is larger than 10 MB.";
  return null;
}

/**
 * Same flow as documents (Ch.15.3): register (name, size, hash) -> PUT the bytes to the presigned URL -> complete.
 * Completion makes the Core read and profile the CSV; a file it cannot use comes back with the reason.
 */
export async function uploadCsv(projectId: string, file: File, onStep: (s: UploadStep) => void,
                                put: typeof fetch = fetch): Promise<{ file?: DataFileRow; error?: string }> {
  onStep("checking");
  const reason = precheckCsv(file);
  if (reason) return { error: reason };
  onStep("hashing");
  const sha256 = await sha256Hex(file);
  onStep("registering");
  const reg = await call(api.POST("/api/v1/projects/{projectId}/data-files", {
    params: { path: { projectId } },
    body: { filename: file.name, sizeBytes: file.size, mimeType: CSV, sha256 },
  }));
  const dataFileId = reg.dataFile!.dataFileId!;
  onStep("uploading");
  let res: Response;
  try {
    res = await put(reg.upload!.url!, { method: reg.upload?.method ?? "PUT", headers: { "Content-Type": CSV }, body: file });
  } catch {
    return { error: "The file could not reach storage. Check your connection and try again." };
  }
  if (!res.ok) return { error: `Storage refused the file (HTTP ${res.status}).` };
  onStep("finishing");
  const done = await call(api.POST("/api/v1/projects/{projectId}/data-files/{dataFileId}/complete", {
    params: { path: { projectId, dataFileId } },
  }));
  onStep("done");
  return { file: done };
}

export function dataUploadError(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.code === "DUPLICATE_DATA_FILE") return "This file is already in the project.";
    if (e.status === 413) return "The file is larger than 10 MB.";
    if (e.status === 415) return "Only CSV files can be uploaded as data.";
    return e.message;
  }
  return e instanceof Error ? e.message : "The upload failed.";
}
