import type { FieldValues, Path, UseFormSetError } from "react-hook-form";
import { ApiError, describe } from "./api-client/client";

/**
 * Puts an API error on the form: field errors on their fields (the API names them as in the request body), the rest
 * as one form-level message. Returns the form-level message, or null when every error found a field.
 */
export function applyApiError<T extends FieldValues>(error: unknown, setError: UseFormSetError<T>,
                                                   fields: readonly Path<T>[]): string | null {
  if (error instanceof ApiError && error.fieldErrors.length > 0) {
    let unplaced = false;
    for (const fe of error.fieldErrors) {
      const name = fe.field.split(".").pop() as Path<T>;
      if (fields.includes(name)) {
        setError(name, { type: "server", message: fe.message });
      } else {
        unplaced = true;
      }
    }
    return unplaced ? describe(error) : null;
  }
  return describe(error);
}

/** Only same-site paths may be used as a post-login destination (no open redirect). */
export function safeNext(next: string | null | undefined): string | null {
  if (!next || !next.startsWith("/") || next.startsWith("//") || next.startsWith("/\\")) return null;
  return next;
}
