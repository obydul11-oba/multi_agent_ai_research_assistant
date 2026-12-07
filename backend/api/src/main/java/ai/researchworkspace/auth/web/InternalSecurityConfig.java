package ai.researchworkspace.auth.web;

import ai.researchworkspace.common.domain.ErrorCodes;
import ai.researchworkspace.common.web.ProblemResponses;
import java.time.Clock;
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
 * <p>Scopes: {@code catalog:publish} for CI publishing and catalog administration. The runtime's scopes and the
 * per-attempt grant token are added in U06. The public reverse proxy blocks {@code /internal} (U21).
 */
@Configuration(proxyBeanMethods = false)
public class InternalSecurityConfig {
    public static final String SCOPE_CATALOG_PUBLISH = "SCOPE_catalog:publish";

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
                        .requestMatchers("/internal/v1/admin/**").hasAuthority(SCOPE_CATALOG_PUBLISH)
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
