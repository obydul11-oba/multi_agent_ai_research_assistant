package ai.researchworkspace.auth.service;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Argon2id password hashing (ADR-012, Ch.25.1). */
@Configuration(proxyBeanMethods = false)
public class PasswordConfig {

    /**
     * OWASP Password Storage Cheat Sheet minimum for Argon2id: m = 19 MiB, t = 2, p = 1.
     * {@link PasswordEncoder#upgradeEncoding} lets stored hashes be strengthened on the next login.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2);
    }
}
