import { api, ApiError, call } from "@/lib/api-client/client";

export const MAX_BYTES = 50 * 1024 * 1024;

export type UploadStep = "checking" | "hashing" | "registering" | "uploading" | "finishing" | "done" | "failed";

export interface UploadResult {
  documentId?: string;
  error?: string;
}

/** SHA-256 of the file in hex: the Core rejects duplicates by hash and verifies the stored bytes (Ch.15.3). */
export async function sha256Hex(file: Blob): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", await file.arrayBuffer());
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

/** A reason the browser can see before asking the server, or null. */
export function precheck(file: File): string | null {
  const pdf = file.type === "application/pdf" || file.name.toLowerCase().endsWith(".pdf");
  if (!pdf) return "Only PDF files can be uploaded.";
  if (file.size === 0) return "The file is empty.";
  if (file.size > MAX_BYTES) return "The file is larger than 50 MB.";
  return null;
}

/**
 * Upload flow of Ch.15.3 step 1: register (name, size, hash) -> PUT the bytes to the presigned storage URL -> complete.
 * The bytes go straight to storage, never through the Core.
 */
export async function uploadPdf(projectId: string, file: File, onStep: (s: UploadStep) => void,
                                put: typeof fetch = fetch): Promise<UploadResult> {
  onStep("checking");
  const reason = precheck(file);
  if (reason) return { error: reason };
  onStep("hashing");
  const sha256 = await sha256Hex(file);
  onStep("registering");
  const reg = await call(api.POST("/api/v1/projects/{projectId}/documents", {
    params: { path: { projectId } },
    body: { filename: file.name, sizeBytes: file.size, mimeType: "application/pdf", sha256 },
  }));
  const documentId = reg.documentId!;
  onStep("uploading");
  let res: Response;
  try {
    res = await put(reg.upload!.url!, {
      method: reg.upload?.method ?? "PUT",
      headers: { "Content-Type": "application/pdf" },
      body: file,
    });
  } catch {
    return { documentId, error: "The file could not reach storage. Check your connection and try again." };
  }
  if (!res.ok) return { documentId, error: `Storage refused the file (HTTP ${res.status}).` };
  onStep("finishing");
  await call(api.POST("/api/v1/projects/{projectId}/documents/{documentId}/complete", {
    params: { path: { projectId, documentId } },
  }));
  onStep("done");
  return { documentId };
}

/** An upload error in words; duplicates name the existing file. */
export function uploadError(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.code === "DUPLICATE_DOCUMENT") return "This file is already in the project.";
    if (e.status === 413) return "The file is larger than 50 MB.";
    if (e.status === 415) return "Only PDF files can be uploaded.";
    if (e.code === "QUOTA_EXCEEDED") return e.message;
    return e.message;
  }
  return e instanceof Error ? e.message : "The upload failed.";
}
