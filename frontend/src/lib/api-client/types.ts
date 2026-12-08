import type { components } from "./schema";

type Schemas = components["schemas"];

export type Me = Schemas["MeResponse"];
export type Project = Schemas["ProjectResponse"];
export type AgentSummary = Schemas["AgentSummary"];
export type CreateProjectBody = Schemas["CreateProjectRequest"];
export type UpdateProjectBody = Schemas["UpdateProjectRequest"];

export type ProjectStatus = "ACTIVE" | "ARCHIVED";
export type ProjectRole = "OWNER" | "EDITOR" | "VIEWER";

/** Preference keys and values the API accepts (PATCH /auth/me, "known preference keys only"). */
export const PREFERENCES = {
  citationStyle: ["apa", "ieee", "harvard", "mla", "chicago"],
  languageLevel: ["simple", "standard", "expert"],
  answerLength: ["short", "medium", "long"],
} as const;
export type PreferenceKey = keyof typeof PREFERENCES;
