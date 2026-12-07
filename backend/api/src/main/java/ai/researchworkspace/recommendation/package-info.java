/**
 * Recommendation engine: intent orchestration, fallback, scorer. Owns: recommendation_requests, recommendations. Never starts executions. (Ch.10)
 *
 * <p>Layers: {@code web} (presentation) -&gt; {@code service} (business) -&gt; {@code repository} (data);
 * {@code domain} holds types shared by all three.
 */
package ai.researchworkspace.recommendation;
