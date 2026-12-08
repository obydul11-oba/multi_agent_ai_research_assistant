package ai.researchworkspace.storage.domain;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * S3-compatible object storage (prefix {@code rw.storage}; SeaweedFS in development, Ch.18.1).
 *
 * @param endpoint       where the Core reaches the store
 * @param publicEndpoint host put into presigned URLs, which the browser and the workers open; defaults to
 *                       {@code endpoint}. Differs when the Core reaches storage on an internal name.
 * @param createBucket   create the bucket at start-up when it is missing (development; production provisions it)
 * @param corsOrigins    web origins allowed to PUT and GET objects from a browser; written as the bucket's CORS rule
 *                       together with the bucket (empty = leave the bucket's CORS as it is)
 */
@ConfigurationProperties("rw.storage")
public record StorageProperties(String endpoint, String publicEndpoint, String region, String bucket,
                                String accessKey, String secretKey, Boolean createBucket, List<String> corsOrigins) {
    public StorageProperties {
        endpoint = blank(endpoint) ? "http://localhost:8333" : endpoint.replaceAll("/+$", "");
        publicEndpoint = blank(publicEndpoint) ? endpoint : publicEndpoint.replaceAll("/+$", "");
        region = blank(region) ? "us-east-1" : region;
        bucket = blank(bucket) ? "research-workspace" : bucket;
        createBucket = createBucket == null || createBucket;
        corsOrigins = corsOrigins == null ? List.of()
                : corsOrigins.stream().map(String::strip).filter(o -> !o.isEmpty()).toList();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
