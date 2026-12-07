/**
 * Tool catalog: grants and log intake. Owns: tools, agent_tools, tool_execution_logs. Never executes tools. (Ch.16)
 *
 * <p>Layers: {@code web} (presentation) -&gt; {@code service} (business) -&gt; {@code repository} (data);
 * {@code domain} holds types shared by all three.
 */
package ai.researchworkspace.tool;
