/**
 * Agent catalog: publish, enable, runtime client. Owns: agents, agent_versions, agent_version_capabilities. No user writes. (Ch.9)
 *
 * <p>Layers: {@code web} (presentation) -&gt; {@code service} (business) -&gt; {@code repository} (data);
 * {@code domain} holds types shared by all three.
 */
package ai.researchworkspace.agent;
