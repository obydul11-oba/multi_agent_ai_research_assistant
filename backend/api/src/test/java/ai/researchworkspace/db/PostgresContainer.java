package ai.researchworkspace.db;

import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** One PostgreSQL 18 + pgvector container shared by all integration tests in the JVM. */
public final class PostgresContainer {
    public static final DockerImageName IMAGE =
            DockerImageName.parse("pgvector/pgvector:0.8.7-pg18").asCompatibleSubstituteFor("postgres");

    public static final PostgreSQLContainer INSTANCE = new PostgreSQLContainer(IMAGE)
            .withDatabaseName("research_workspace")
            .withUsername("rw")
            .withPassword("rw-test");

    private PostgresContainer() {}
}
