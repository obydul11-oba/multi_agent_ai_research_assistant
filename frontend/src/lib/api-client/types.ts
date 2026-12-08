import type { components } from "./schema";

type Schemas = components["schemas"];

export type Me = Schemas["MeResponse"];
export type Project = Schemas["ProjectResponse"];
export type AgentSummary = Schemas["AgentSummary"];
export type CreateProjectBody = Schemas["CreateProjectRequest"];
export type UpdateProjectBody = Schemas["UpdateProjectRequest"];
export type AgentDetail = Schemas["AgentDetail"];
export type Recommendations = Schemas["RecommendationResponse"];
export type Recommendation = Schemas["RecommendationView"];
export type Conversation = Schemas["ConversationResponse"];
export type Message = Schemas["MessageResponse"];
export type Execution = Schemas["ExecutionView"];
export type ExecutionSummary = Schemas["ExecutionSummary"];
export type Timeline = Schemas["TimelineResponse"];
export type TimelineEvent = Schemas["TimelineEvent"];
export type DocumentRow = Schemas["DocumentView"];
export type DocumentStatusDetail = Schemas["DocumentStatusResponse"];
export type Finding = Schemas["FindingView"];
export type FindingDetail = Schemas["FindingDetailView"];
export type Evidence = Schemas["EvidenceView"];
export type Source = Schemas["SourceView"];
export type SearchHit = Schemas["SearchItem"];
export type Note = Schemas["NoteResponse"];
export type Handoff = Schemas["HandoffView"];
export type Passage = Schemas["PassageView"];
export type DataFileRow = Schemas["DataFileView"];

/** Ch.11.1 execution states. */
export type ExecutionStatus = "CREATED" | "QUEUED" | "RUNNING" | "WAITING_FOR_USER" | "COMPLETED" | "FAILED"
  | "CANCELLED";

/** A prerequisite as the agent manifest and the recommendation engine state it (Ch.9.3, D12). */
export interface Prerequisite {
  type?: string;
  minimum?: number;
  severity?: string;
  capability?: string | null;
  note?: string | null;
}

export type ProjectStatus = "ACTIVE" | "ARCHIVED";
export type ProjectRole = "OWNER" | "EDITOR" | "VIEWER";

/** Preference keys and values the API accepts (PATCH /auth/me, "known preference keys only"). */
export const PREFERENCES = {
  citationStyle: ["apa", "ieee", "harvard", "mla", "chicago"],
  languageLevel: ["simple", "standard", "expert"],
  answerLength: ["short", "medium", "long"],
} as const;
export type PreferenceKey = keyof typeof PREFERENCES;
