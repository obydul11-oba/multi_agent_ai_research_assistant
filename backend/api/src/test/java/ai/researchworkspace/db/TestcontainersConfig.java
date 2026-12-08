package ai.researchworkspace.db;

import ai.researchworkspace.testsupport.FakeRuntime;
import ai.researchworkspace.testsupport.SeaweedContainer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real PostgreSQL 18 + pgvector, Redis 8 and SeaweedFS (S3) for integration tests; the runtime's internal API is the
 * in-process {@link FakeRuntime}.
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

    /** Account emails are recorded, not sent (U21). */
    @Bean
    @org.springframework.context.annotation.Primary
    ai.researchworkspace.testsupport.RecordingMailer recordingMailer() {
        return new ai.researchworkspace.testsupport.RecordingMailer();
    }

    @Bean
    DynamicPropertyRegistrar fakeRuntime() {
        return registry -> registry.add("rw.runtime.base-url", FakeRuntime::url);
    }

    @Bean
    DynamicPropertyRegistrar objectStorage() {
        return registry -> {
            registry.add("rw.storage.endpoint", SeaweedContainer::endpoint);
            registry.add("rw.storage.access-key", () -> SeaweedContainer.ACCESS_KEY);
            registry.add("rw.storage.secret-key", () -> SeaweedContainer.SECRET_KEY);
            registry.add("rw.storage.bucket", () -> SeaweedContainer.BUCKET);
        };
    }
}
