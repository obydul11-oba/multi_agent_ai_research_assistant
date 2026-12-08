package ai.researchworkspace.knowledge.domain;

import java.util.List;
import java.util.UUID;

/**
 * A project source an agent may cite (blueprint Ch.12.10 "may cite only sources present in the project"): not
 * excluded and not a duplicate of another, with the project document that holds its text, if any.
 */
public record CitableSource(UUID sourceId, String sourceType, String title, List<String> authors, Integer year,
                            String venue, String doi, String url, String verificationStatus, String inclusion,
                            UUID documentId) {}
