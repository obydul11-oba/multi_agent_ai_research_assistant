package ai.researchworkspace.testsupport;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

/** Uploads documents through the real endpoints and object storage (U09 flow), for integration tests. */
public final class TestDocuments {
    public static final HttpClient HTTP = HttpClient.newHttpClient();

    /** A small PDF-looking file whose content differs by {@code text}. */
    public static byte[] pdf(String text) {
        return ("%PDF-1.7\n1 0 obj << /Type /Catalog >> endobj\n% " + text + "\n%%EOF\n")
                .getBytes(StandardCharsets.US_ASCII);
    }

    public static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static int put(String url, byte[] bytes, String contentType) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    public static HttpResponse<byte[]> get(String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /** Registers, uploads and completes a document (or a new version of {@code documentId} when not null). */
    public static UUID upload(MockMvc mvc, SignedIn user, UUID projectId, UUID documentId, String filename,
                              byte[] bytes) throws Exception {
        String base = "/api/v1/projects/" + projectId + "/documents";
        String path = documentId == null ? base : base + "/" + documentId + "/versions";
        String body = new JsonMapper().writeValueAsString(Map.of("filename", filename, "sizeBytes", bytes.length,
                "mimeType", "application/pdf", "sha256", sha(bytes)));
        MvcResult reg = mvc.perform(user.apply(post(path)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn();
        String json = reg.getResponse().getContentAsString();
        UUID doc = documentId != null ? documentId : UUID.fromString(JsonPath.read(json, "$.documentId"));
        int code = put(JsonPath.read(json, "$.upload.url"), bytes, "application/pdf");
        if (code != 200) {
            throw new IllegalStateException("PUT returned " + code);
        }
        mvc.perform(user.apply(post(base + "/" + doc + "/complete"))).andExpect(status().isAccepted());
        return doc;
    }

    private TestDocuments() {}
}
