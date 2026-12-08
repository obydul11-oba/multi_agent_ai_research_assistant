package ai.researchworkspace.project.domain;

import java.util.UUID;

/** A note matched by full-text search (FR-10), with a plain-text snippet and its rank. */
public record NoteHit(UUID id, String title, String snippet, double rank) {}
