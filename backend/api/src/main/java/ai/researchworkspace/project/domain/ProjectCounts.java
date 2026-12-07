package ai.researchworkspace.project.domain;

/** Summary counters shown on the project page (Ch.20.4 GET project "with counts"). */
public record ProjectCounts(long documents, long approvedFindings, long sources, long notes) {}
