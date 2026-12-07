package ai.researchworkspace.storage.domain;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * S3-compatible object storage (prefix {@code rw.storage}; SeaweedFS in development, Ch.18.1).
 *
 * @param endpoint       where the Core reaches the store
 * @param publicEndpoint host put into presigned URLs, which the browser and the workers open; defaults to
 *                       {@code endpoint}. Differs when the Core reaches storage on an internal name.
 * @param createBucket   create the bucket at start-up when it is missing (development; production provisions it)
 */
@ConfigurationProperties("rw.storage")
public record StorageProperties(String endpoint, String publicEndpoint, String region, String bucket,
                                String accessKey, String secretKey, Boolean createBucket) {
    public StorageProperties {
        endpoint = blank(endpoint) ? "http://localhost:8333" : endpoint.replaceAll("/+$", "");
        publicEndpoint = blank(publicEndpoint) ? endpoint : publicEndpoint.replaceAll("/+$", "");
        region = blank(region) ? "us-east-1" : region;
        bucket = blank(bucket) ? "research-workspace" : bucket;
        createBucket = createBucket == null || createBucket;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
