/**
 * Knowledge Hub: sources, findings, evidence, search. Owns: project_sources, research_findings, finding_evidence. Must never depend on execution. (Ch.15, Ch.23, Ch.24)
 *
 * <p>Layers: {@code web} (presentation) -&gt; {@code service} (business) -&gt; {@code repository} (data);
 * {@code domain} holds types shared by all three.
 */
package ai.researchworkspace.knowledge;
