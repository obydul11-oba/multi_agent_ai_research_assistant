package ai.researchworkspace.auth.web;

import ai.researchworkspace.common.domain.ErrorCodes;
import ai.researchworkspace.common.web.ProblemResponses;
import java.time.Clock;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security for {@code /internal/**} (blueprint Ch.19.4, Ch.19.6): stateless, no session, no CSRF, bearer service
 * JWT only. Runs before the browser chain ({@link SecurityConfig}) and never falls through to it.
 *
 * <p>{@code /internal/v1/admin/**}: issuer {@code ci-publisher} with scope {@code catalog:publish}.
 * {@code /internal/v1/executions/**}: issuer {@code agent-runtime}; attempt-scoped calls additionally carry the
 * per-attempt grant token, checked by the execution module. {@code /internal/v1/ingestion-jobs/**}: issuer
 * {@code agent-runtime}; callbacks name the attempt number they hold, checked by the document module. The public reverse proxy blocks {@code /internal} (U21).
 */
@Configuration(proxyBeanMethods = false)
public class InternalSecurityConfig {
    public static final String SCOPE_CATALOG_PUBLISH = "SCOPE_catalog:publish";
    public static final String CI_PUBLISHER = "ci-publisher";
    public static final String AGENT_RUNTIME = "agent-runtime";

    /**
     * The caller's identity is the token's issuer (each issuer has its own key), not a scope it asserts about itself:
     * a runtime token cannot publish the catalog by claiming {@code catalog:publish}, nor a CI token run executions.
     */
    static AuthorizationManager<RequestAuthorizationContext> issuerWithAuthority(String issuer, String authority) {
        return (authentication, context) -> {
            Authentication a = authentication.get();
            boolean ok = a instanceof JwtAuthenticationToken jwt
                    && issuer.equals(jwt.getToken().getClaimAsString("iss"))
                    && (authority == null || a.getAuthorities().stream()
                            .anyMatch(g -> authority.equals(g.getAuthority())));
            return new AuthorizationDecision(ok);
        };
    }

    @Bean
    InternalJwtDecoder internalJwtDecoder(InternalAuthProperties props, Clock clock) {
        return new InternalJwtDecoder(props, clock);
    }

    @Bean
    @Order(1)
    SecurityFilterChain internalSecurity(HttpSecurity http, InternalJwtDecoder decoder, JsonMapper json)
            throws Exception {
        http
                .securityMatcher("/internal/**")
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/internal/v1/admin/**")
                        .access(issuerWithAuthority(CI_PUBLISHER, SCOPE_CATALOG_PUBLISH))
                        .requestMatchers("/internal/v1/executions/**").access(issuerWithAuthority(AGENT_RUNTIME, null))
                        .requestMatchers("/internal/v1/ingestion-jobs/**").access(issuerWithAuthority(AGENT_RUNTIME, null))
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.decoder(decoder))
                        .authenticationEntryPoint((req, res, ex) -> ProblemResponses.write(res, json, 401,
                                ErrorCodes.UNAUTHENTICATED, "A valid service token is required"))
                        .accessDeniedHandler((req, res, ex) -> ProblemResponses.write(res, json, 403,
                                ErrorCodes.FORBIDDEN, "The service token lacks the required scope")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> ProblemResponses.write(res, json, 401,
                                ErrorCodes.UNAUTHENTICATED, "A valid service token is required"))
                        .accessDeniedHandler((req, res, ex) -> ProblemResponses.write(res, json, 403,
                                ErrorCodes.FORBIDDEN, "The service token lacks the required scope")))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .anonymous(AbstractHttpConfigurer::disable);
        return http.build();
    }
}
