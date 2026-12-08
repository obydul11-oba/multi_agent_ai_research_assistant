package ai.researchworkspace.project.domain;

/** The project facts an agent sees at the top of its context (blueprint Ch.8.2 "project header"). */
public record ProjectHeader(String name, String researchTopic, String researchDomain, String description) {}
