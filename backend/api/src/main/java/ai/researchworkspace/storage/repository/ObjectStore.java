package ai.researchworkspace.storage.repository;

import ai.researchworkspace.storage.domain.ObjectFacts;
import ai.researchworkspace.storage.domain.PresignedUrl;
import ai.researchworkspace.storage.domain.StorageProperties;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Object storage adapter on the S3 API (blueprint Ch.7.1 {@code storage}: presign, delete; Ch.18.1). It makes no
 * authorisation decisions: callers pass keys they have already authorised.
 *
 * <p>Presigned PUTs sign the content type and length, so the URL accepts exactly the registered file (Ch.15.3 "limited
 * to one key, size and type"). Path-style addressing, because SeaweedFS and most self-hosted stores need it. Checksums
 * are computed only when the API requires them, which keeps the requests portable across S3 implementations.
 */
@Repository
public class ObjectStore implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ObjectStore.class);

    private final StorageProperties props;
    private final S3Client s3;
    private final S3Presigner presigner;
    /** Signs URLs for services on the private network (ingestion workers), on the internal endpoint (D101). */
    private final S3Presigner servicePresigner;

    public ObjectStore(StorageProperties props) {
        this.props = props;
        var credentials = StaticCredentialsProvider.create(
                AwsBasicCredentials.create(nonNull(props.accessKey()), nonNull(props.secretKey())));
        var pathStyle = S3Configuration.builder().pathStyleAccessEnabled(true).build();
        this.s3 = S3Client.builder()
                .endpointOverride(URI.create(props.endpoint()))
                .region(Region.of(props.region()))
                .credentialsProvider(credentials)
                .serviceConfiguration(pathStyle)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED)
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(3)).socketTimeout(Duration.ofSeconds(30)))
                .build();
        this.presigner = S3Presigner.builder()
                .endpointOverride(URI.create(props.publicEndpoint()))
                .region(Region.of(props.region()))
                .credentialsProvider(credentials)
                .serviceConfiguration(pathStyle)
                .build();
        this.servicePresigner = S3Presigner.builder()
                .endpointOverride(URI.create(props.endpoint()))
                .region(Region.of(props.region()))
                .credentialsProvider(credentials)
                .serviceConfiguration(pathStyle)
                .build();
    }

    /** Creates the bucket if it is missing (development convenience, {@code rw.storage.create-bucket}). */
    public void ensureBucket() {
        try {
            s3.headBucket(b -> b.bucket(props.bucket()));
        } catch (NoSuchBucketException e) {
            s3.createBucket(b -> b.bucket(props.bucket()));
            log.info("created bucket {}", props.bucket());
        } catch (S3Exception e) {
            if (e.statusCode() != 404) {
                throw e;
            }
            s3.createBucket(b -> b.bucket(props.bucket()));
            log.info("created bucket {}", props.bucket());
        }
    }

    /**
     * Lets the web app upload and read objects straight from the browser (Ch.15.3 step 1), from {@code origins} only.
     * Without a rule SeaweedFS answers any origin.
     */
    public void allowBrowserOrigins(List<String> origins) {
        s3.putBucketCors(b -> b.bucket(props.bucket()).corsConfiguration(c -> c.corsRules(r -> r
                .allowedOrigins(origins).allowedMethods("GET", "PUT", "HEAD")
                .allowedHeaders("content-type", "content-length").exposeHeaders("ETag").maxAgeSeconds(600))));
        log.info("bucket {} accepts browser requests from {}", props.bucket(), origins);
    }

    /**
     * A URL that accepts one PUT of {@code contentType} at {@code key}; of exactly {@code sizeBytes} bytes unless
     * that is null (worker-written objects whose size is not known in advance).
     */
    public PresignedUrl presignPut(String key, String contentType, Long sizeBytes, Duration ttl) {
        var req = presigner.presignPutObject(p -> p.signatureDuration(ttl).putObjectRequest(o -> o
                .bucket(props.bucket()).key(key).contentType(contentType).contentLength(sizeBytes)));
        return new PresignedUrl(req.url().toString(), "PUT", ttl.toSeconds());
    }

    /** A PUT of an object written by a worker (size unknown in advance), on the internal endpoint. */
    public PresignedUrl presignPutForService(String key, String contentType, Duration ttl) {
        var req = servicePresigner.presignPutObject(p -> p.signatureDuration(ttl).putObjectRequest(o -> o
                .bucket(props.bucket()).key(key).contentType(contentType)));
        return new PresignedUrl(req.url().toString(), "PUT", ttl.toSeconds());
    }

    /**
     * A plain download URL for a worker (no response overrides), on the internal endpoint: the ingestion worker has
     * no route to the public storage host in production (D101).
     */
    public PresignedUrl presignGet(String key, Duration ttl) {
        var req = servicePresigner.presignGetObject(p -> p.signatureDuration(ttl).getObjectRequest(o -> o
                .bucket(props.bucket()).key(key)));
        return new PresignedUrl(req.url().toString(), "GET", ttl.toSeconds());
    }

    /**
     * A URL that downloads {@code key}. The response is forced to {@code contentType} and to an attachment named
     * {@code downloadName}, so a stored file is never rendered as a page of this site (Ch.25 uploads).
     */
    public PresignedUrl presignGet(String key, String contentType, String downloadName, Duration ttl) {
        String disposition = "attachment; filename=\"" + downloadName.replaceAll("[^A-Za-z0-9._ -]", "_") + "\"";
        var req = presigner.presignGetObject(p -> p.signatureDuration(ttl).getObjectRequest(o -> o
                .bucket(props.bucket()).key(key).responseContentType(contentType)
                .responseContentDisposition(disposition)));
        return new PresignedUrl(req.url().toString(), "GET", ttl.toSeconds());
    }

    /**
     * Reads the object once, counting, hashing and keeping its first bytes. Stops after {@code maxBytes} + 1 bytes,
     * so an oversized object is detected without reading all of it. Empty when the object does not exist.
     */
    public Optional<ObjectFacts> inspect(String key, long maxBytes) {
        MessageDigest sha = sha256();
        byte[] head = new byte[ObjectFacts.HEAD_BYTES];
        int headLen = 0;
        long size = 0;
        try (InputStream in = s3.getObject(b -> b.bucket(props.bucket()).key(key))) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (headLen < head.length) {
                    int take = Math.min(n, head.length - headLen);
                    System.arraycopy(buf, 0, head, headLen, take);
                    headLen += take;
                }
                sha.update(buf, 0, n);
                size += n;
                if (size > maxBytes) {
                    break;
                }
            }
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw e;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Optional.of(new ObjectFacts(size, HexFormat.of().formatHex(sha.digest()),
                Arrays.copyOf(head, headLen)));
    }

    /**
     * Reads the whole object into memory, for small files the Core itself must parse (CSV data files). Reads at most
     * {@code maxBytes} + 1 bytes, so a result longer than {@code maxBytes} means the object is too large. Empty when
     * the object does not exist.
     */
    public Optional<byte[]> read(String key, int maxBytes) {
        try (InputStream in = s3.getObject(b -> b.bucket(props.bucket()).key(key))) {
            return Optional.of(in.readNBytes(maxBytes + 1));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw e;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Deletes the objects one by one; keys that do not exist are ignored (S3 semantics). Single deletes, because the
     * batch call needs a request checksum that not every S3-compatible store accepts; a document has few objects.
     */
    public void delete(Collection<String> keys) {
        keys.forEach(this::delete);
    }

    public void delete(String key) {
        s3.deleteObject(b -> b.bucket(props.bucket()).key(key));
    }

    /**
     * Deletes every object whose key starts with {@code prefix} (a purged project's files, Ch.17.8). Returns the
     * number deleted. The prefix must end with "/" so one project's prefix never matches another's.
     */
    public int deletePrefix(String prefix) {
        if (prefix == null || !prefix.endsWith("/") || prefix.length() < 3) {
            throw new IllegalArgumentException("prefix must be a non-trivial folder: " + prefix);
        }
        int deleted = 0;
        for (var page : s3.listObjectsV2Paginator(b -> b.bucket(props.bucket()).prefix(prefix))) {
            for (var object : page.contents()) {
                delete(object.key());
                deleted++;
            }
        }
        return deleted;
    }

    @Override
    public void close() {
        presigner.close();
        servicePresigner.close();
        s3.close();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
