package ai.researchworkspace.testsupport;

import java.time.Duration;
import java.util.UUID;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * SeaweedFS with its S3 gateway, started the way infra/compose.yaml starts it, with credentials made up per run.
 * Shared by all integration tests in the JVM.
 */
public final class SeaweedContainer {
    public static final String ACCESS_KEY = "test-" + UUID.randomUUID().toString().substring(0, 8);
    public static final String SECRET_KEY = UUID.randomUUID().toString();
    public static final String BUCKET = "rw-test";

    public static final GenericContainer<?> INSTANCE = new GenericContainer<>("chrislusf/seaweedfs:4.56")
            .withEnv("S3_ACCESS_KEY", ACCESS_KEY)
            .withEnv("S3_SECRET_KEY", SECRET_KEY)
            .withCreateContainerCmdModifier(c -> c.withEntrypoint("/bin/sh", "-c"))
            .withCommand(new String[] {"printf '{\"identities\":[{\"name\":\"rw\",\"credentials\":[{\"accessKey\":\"%s\","
                    + "\"secretKey\":\"%s\"}],\"actions\":[\"Admin\",\"Read\",\"Write\",\"List\",\"Tagging\"]}]}' "
                    + "\"$S3_ACCESS_KEY\" \"$S3_SECRET_KEY\" > /tmp/s3.json && exec /usr/bin/weed server -dir=/data "
                    + "-ip.bind=0.0.0.0 -master.volumeSizeLimitMB=64 -s3 -s3.port=8333 -s3.config=/tmp/s3.json"})
            .withExposedPorts(8333)
            .waitingFor(Wait.forListeningPorts(8333).withStartupTimeout(Duration.ofSeconds(90)));

    public static String endpoint() {
        if (!INSTANCE.isRunning()) {
            INSTANCE.start();
        }
        return "http://" + INSTANCE.getHost() + ":" + INSTANCE.getMappedPort(8333);
    }

    private SeaweedContainer() {}
}
