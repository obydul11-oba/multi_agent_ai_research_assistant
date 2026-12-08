import { z } from "zod";

/** Same limits as the API (Ch.20.3); the API stays the authority (e.g. the breached-password check). */
export const loginSchema = z.object({
  email: z.string().trim().min(1, "Enter your email address").max(254),
  password: z.string().min(1, "Enter your password").max(128),
});

export const registerSchema = z.object({
  displayName: z.string().trim().min(1, "Enter a name").max(100, "At most 100 characters"),
  email: z.email("Enter a valid email address").max(254),
  password: z.string().min(12, "Use at least 12 characters").max(128, "At most 128 characters"),
});

export type LoginValues = z.infer<typeof loginSchema>;
export type RegisterValues = z.infer<typeof registerSchema>;
