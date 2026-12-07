/**
 * Conversations: threads and messages. Owns: conversations, messages. Never shares history across agents. (Ch.7.1)
 *
 * <p>Layers: {@code web} (presentation) -&gt; {@code service} (business) -&gt; {@code repository} (data);
 * {@code domain} holds types shared by all three.
 */
package ai.researchworkspace.conversation;
