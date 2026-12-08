import { z } from "zod";

/** Ch.20.4 limits: name 1-200, topic up to 2,000, domain up to 200, description up to 10,000. */
export const projectSchema = z.object({
  name: z.string().trim().min(1, "Enter a name").max(200, "At most 200 characters"),
  researchTopic: z.string().trim().max(2000, "At most 2,000 characters"),
  researchDomain: z.string().trim().max(200, "At most 200 characters"),
  description: z.string().trim().max(10000, "At most 10,000 characters"),
});

export type ProjectValues = z.infer<typeof projectSchema>;

export const PROJECT_FIELDS = ["name", "researchTopic", "researchDomain", "description"] as const;
