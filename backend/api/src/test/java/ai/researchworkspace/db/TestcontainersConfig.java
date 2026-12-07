package ai.researchworkspace.db;

import ai.researchworkspace.testsupport.FakeRuntime;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real PostgreSQL 18 + pgvector and Redis 8 for integration tests, wired in by @ServiceConnection; the runtime's
 * internal API is the in-process {@link FakeRuntime}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfig {
    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return PostgresContainer.INSTANCE;
    }

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return new GenericContainer<>("redis:8.12.1").withExposedPorts(6379);
    }

    @Bean
    DynamicPropertyRegistrar fakeRuntime() {
        return registry -> registry.add("rw.runtime.base-url", FakeRuntime::url);
    }
}
