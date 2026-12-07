/**
 * Authentication: register, login, logout, server sessions (Redis), CSRF. Owns no tables. (Ch.7.1, Ch.20.3, Ch.25)
 *
 * <p>Layers: {@code web} (presentation) -&gt; {@code service} (business) -&gt; {@code repository} (data);
 * {@code domain} holds types shared by all three.
 */
package ai.researchworkspace.auth;
