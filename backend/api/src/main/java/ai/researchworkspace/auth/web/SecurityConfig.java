package ai.researchworkspace.auth.web;

import ai.researchworkspace.common.domain.ErrorCodes;
import ai.researchworkspace.common.web.ProblemResponses;
import ai.researchworkspace.user.service.UserService;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Browser security (ADR-012, Ch.20.1, Ch.25.1): deny by default, server-side session, CSRF token in the
 * {@code X-CSRF-Token} header for every state-changing call except register and login, problem-JSON 401/403.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {
    public static final String CSRF_HEADER = "X-CSRF-Token";
    public static final String SESSION_COOKIE = "rw_session";
    /** Auth routes used without a session (no CSRF token exists yet). */
    static final String[] PUBLIC_AUTH = {"/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/verify-email",
            "/api/v1/auth/verify-email/resend", "/api/v1/auth/password-reset", "/api/v1/auth/password-reset/confirm"};

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    CsrfTokenRepository csrfTokenRepository() {
        HttpSessionCsrfTokenRepository repository = new HttpSessionCsrfTokenRepository();
        repository.setHeaderName(CSRF_HEADER);
        return repository;
    }

    @Bean
    SessionManager sessionManager(SecurityContextRepository contexts, CsrfTokenRepository csrf) {
        return new SessionManager(contexts, csrf);
    }

    /**
     * The session cookie (ADR-012, Ch.20.1): {@code rw_session}, HttpOnly, Secure, SameSite=Lax. Declared explicitly
     * rather than through {@code server.servlet.session.cookie.*}, which Spring Boot applies only when an embedded
     * server is configured; this way the attributes hold everywhere, including MockMvc tests.
     */
    @Bean
    CookieSerializer cookieSerializer(@Value("${rw.session.cookie-secure:true}") boolean secure) {
        DefaultCookieSerializer serializer = new DefaultCookieSerializer();
        serializer.setCookieName(SESSION_COOKIE);
        serializer.setCookiePath("/");
        serializer.setUseHttpOnlyCookie(true);
        serializer.setUseSecureCookie(secure);
        serializer.setSameSite("Lax");
        return serializer;
    }

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Replaces Spring Boot's generated in-memory user: there is no username/password login path besides ours. */
    @Bean
    UserDetailsService noUserDetails() {
        return username -> {
            throw new UsernameNotFoundException("Form and basic login are disabled");
        };
    }

    /** Browser chain: everything not matched by {@link InternalSecurityConfig} (order 1). */
    @Bean
    @Order(2)
    SecurityFilterChain apiSecurity(HttpSecurity http, SecurityContextRepository contexts, CsrfTokenRepository csrf,
                                    SessionManager sessions, UserService users, Clock clock, JsonMapper json)
            throws Exception {
        http
                .csrf(c -> c
                        .csrfTokenRepository(csrf)
                        // Plain (unmasked) token: the SPA sends back exactly the value it received.
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers(PUBLIC_AUTH))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, PUBLIC_AUTH).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers(HttpMethod.GET, "/livez", "/readyz").permitAll()
                        // Metrics: on the management port in production, which the proxy never routes (D99).
                        .requestMatchers(HttpMethod.GET, "/actuator/prometheus").permitAll()
                        .requestMatchers("/error").permitAll()
                        // The public API description (no data; off with API_DOCS_ENABLED=false).
                        .requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs.yaml").permitAll()
                        .anyRequest().authenticated())
                .securityContext(s -> s.securityContextRepository(contexts))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(unauthenticated(json))
                        .accessDeniedHandler(accessDenied(json)))
                .headers(h -> h
                        .contentSecurityPolicy(p -> p.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
                        .referrerPolicy(r -> r.policy(ReferrerPolicy.NO_REFERRER)))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .anonymous(a -> {})
                .addFilterBefore(new ActiveSessionFilter(users, sessions, clock), AuthorizationFilter.class);
        return http.build();
    }

    static AuthenticationEntryPoint unauthenticated(JsonMapper json) {
        return (request, response, ex) -> ProblemResponses.write(response, json, 401,
                ErrorCodes.UNAUTHENTICATED, "Sign in to continue");
    }

    /** 401 when the caller is not signed in at all; otherwise 403 CSRF_INVALID or INSUFFICIENT_ROLE. */
    static AccessDeniedHandler accessDenied(JsonMapper json) {
        return (request, response, ex) -> {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth == null || auth instanceof AnonymousAuthenticationToken) {
                ProblemResponses.write(response, json, 401, ErrorCodes.UNAUTHENTICATED, "Sign in to continue");
            } else if (ex instanceof CsrfException) {
                ProblemResponses.write(response, json, 403, ErrorCodes.CSRF_INVALID,
                        "Missing or invalid " + CSRF_HEADER + " header");
            } else {
                ProblemResponses.write(response, json, 403, ErrorCodes.INSUFFICIENT_ROLE,
                        "You do not have permission for this action");
            }
        };
    }
}
