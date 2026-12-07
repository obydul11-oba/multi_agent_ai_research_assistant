package ai.researchworkspace.document.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.document.domain.DocumentCommands;
import ai.researchworkspace.document.service.DocumentMaintenance;
import ai.researchworkspace.storage.repository.ObjectStore;
import ai.researchworkspace.testsupport.TestAgents;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * Documents through HTTP against real PostgreSQL, Redis and SeaweedFS (blueprint Ch.15.3 steps 1-3, Ch.20.10,
 * Ch.17.8): register, PUT to the presigned URL, complete, INGEST command, reads, versions, rejection, delete and
 * purge, the sweeper, quotas and access.
 */
@IntegrationTest
class DocumentIntegrationTest {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final JsonMapper JSON = new JsonMapper();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired DocumentMaintenance maintenance;
    @Autowired ObjectStore store;
    @Autowired StringRedisTemplate redis;
    @Autowired AgentCatalogService catalog;

    SignedIn owner;
    UUID projectId;

    @BeforeEach
    void setUp() throws Exception {
        owner = TestUsers.signUp(mvc, "doc");
        projectId = project(owner);
    }

    // ---- happy path -------------------------------------------------------------------------------------------

    @Test
    void registerUploadCompleteQueueAndRead() throws Exception {
        byte[] pdf = pdf("first paper");
        MvcResult reg = register(owner, projectId, "Rice_blast survey.pdf", pdf)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString("/documents/")))
                .andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.upload.method").value("PUT"))
                .andExpect(jsonPath("$.upload.expiresInSeconds").value(600))
                .andReturn();
        UUID doc = id(reg, "$.documentId");
        String url = JsonPath.read(body(reg), "$.upload.url");
        assertThat(url).contains("/projects/" + projectId + "/documents/" + doc + "/v1.pdf")
                .doesNotContain("Rice_blast");   // never the user's file name in keys (Ch.22.1)

        mvc.perform(owner.apply(get(docPath(doc) + "/status")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING_UPLOAD"));

        assertThat(put(url, pdf)).isEqualTo(200);
        complete(owner, doc).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.documentId").value(doc.toString()))
                .andExpect(jsonPath("$.status").value("PROCESSING"));

        // One transaction: version, job, outbox row, and a PAPER source linked to the document.
        assertThat(one("SELECT sha256 FROM document_versions WHERE document_id = '" + doc + "'")).isEqualTo(sha(pdf));
        UUID job = UUID.fromString(one("SELECT j.id::text FROM ingestion_jobs j JOIN document_versions v"
                + " ON v.id = j.document_version_id WHERE v.document_id = '" + doc + "' AND j.status = 'QUEUED'"));
        assertThat(one("SELECT s.title || '|' || s.source_type FROM project_sources s JOIN documents d"
                + " ON d.source_id = s.id WHERE d.id = '" + doc + "'")).isEqualTo("Rice blast survey|PAPER");

        // The relay publishes identifiers only to the ingestion stream (Ch.19.1).
        long before = streamLength();
        assertThat(maintenance.relayOnce()).isGreaterThanOrEqualTo(1);
        assertThat(streamLength()).isGreaterThan(before);
        assertThat(lastCommands()).anySatisfy(m -> assertThat(m).containsEntry("type", "INGEST")
                .containsEntry("ingestionJobId", job.toString()).containsEntry("schema", "1"));

        mvc.perform(owner.apply(get(docPath(doc) + "/status"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSING"))
                .andExpect(jsonPath("$.stage").value("VALIDATE"))
                .andExpect(jsonPath("$.jobStatus").value("QUEUED"))
                .andExpect(jsonPath("$.versionNo").value(1));
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/documents"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].documentId").value(doc.toString()))
                .andExpect(jsonPath("$.items[0].filename").value("Rice_blast survey.pdf"))
                .andExpect(jsonPath("$.nextCursor").isEmpty());

        // The content URL downloads the same bytes, as an attachment.
        MvcResult content = mvc.perform(owner.apply(get(docPath(doc) + "/content")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.expiresInSeconds").value(300)).andReturn();
        HttpResponse<byte[]> got = HTTP.send(HttpRequest.newBuilder(URI.create(JsonPath.read(body(content), "$.url")))
                .build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(got.statusCode()).isEqualTo(200);
        assertThat(got.body()).isEqualTo(pdf);
        assertThat(got.headers().firstValue("Content-Disposition")).hasValueSatisfying(v ->
                assertThat(v).startsWith("attachment"));

        // Completing again answers the same, and creates nothing new.
        complete(owner, doc).andExpect(status().isAccepted()).andExpect(jsonPath("$.versionNo").value(1));
        assertThat(one("SELECT count(*)::text FROM ingestion_jobs j JOIN document_versions v"
                + " ON v.id = j.document_version_id WHERE v.document_id = '" + doc + "'")).isEqualTo("1");
    }

    // ---- validation -------------------------------------------------------------------------------------------

    @Test
    void registrationIsValidated() throws Exception {
        byte[] pdf = pdf("validated");
        String sha = sha(pdf);
        String base = "/api/v1/projects/" + projectId + "/documents";
        postJson(owner, base, Map.of("filename", "a.docx", "sizeBytes", 10, "mimeType",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "sha256", sha))
                .andExpect(status().isUnsupportedMediaType());
        postJson(owner, base, Map.of("filename", "a.txt", "sizeBytes", 10, "mimeType", "application/pdf", "sha256", sha))
                .andExpect(status().isUnsupportedMediaType());
        postJson(owner, base, Map.of("filename", "big.pdf", "sizeBytes", 50L * 1024 * 1024 + 1,
                "mimeType", "application/pdf", "sha256", sha))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
        postJson(owner, base, Map.of("filename", "a.pdf", "sizeBytes", 10, "mimeType", "application/pdf",
                "sha256", "not-a-hash")).andExpect(status().isBadRequest());
        postJson(owner, base, Map.of("sizeBytes", 10, "mimeType", "application/pdf", "sha256", sha))
                .andExpect(status().isBadRequest());
        postJson(owner, base, Map.of("filename", "a.pdf", "sizeBytes", 0, "mimeType", "application/pdf", "sha256", sha))
                .andExpect(status().isBadRequest());

        // The same file twice: 409 with the existing document.
        UUID first = id(register(owner, projectId, "a.pdf", pdf).andExpect(status().isCreated()).andReturn(),
                "$.documentId");
        register(owner, projectId, "copy.pdf", pdf).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_DOCUMENT"))
                .andExpect(jsonPath("$.documentId").value(first.toString()));
        // ... but another project may hold it.
        register(owner, project(owner), "a.pdf", pdf).andExpect(status().isCreated());
    }

    @Test
    void quotaCountsDocumentsInTheProject() throws Exception {
        jdbc.sql("""
                INSERT INTO documents (project_id, uploaded_by, filename, status)
                SELECT :p, :u, 'filler-' || g || '.pdf', 'READY' FROM generate_series(1, 500) g
                """).param("p", projectId).param("u", owner.id()).update();
        register(owner, projectId, "one-too-many.pdf", pdf("quota")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("QUOTA_EXCEEDED"));
    }

    // ---- completion failures ----------------------------------------------------------------------------------

    @Test
    void completingWithoutAnUploadIsUploadMissing() throws Exception {
        byte[] pdf = pdf("not uploaded");
        MvcResult reg = register(owner, projectId, "late.pdf", pdf).andExpect(status().isCreated()).andReturn();
        UUID doc = id(reg, "$.documentId");
        complete(owner, doc).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("UPLOAD_MISSING"));
        // The upload is still pending: uploading now and retrying works.
        assertThat(put(JsonPath.read(body(reg), "$.upload.url"), pdf)).isEqualTo(200);
        complete(owner, doc).andExpect(status().isAccepted());
    }

    @Test
    void aFileThatIsNotAPdfIsRejectedAndDeleted() throws Exception {
        byte[] text = "This is plain text, not a PDF at all.".getBytes(StandardCharsets.UTF_8);
        MvcResult reg = register(owner, projectId, "fake.pdf", text).andExpect(status().isCreated()).andReturn();
        UUID doc = id(reg, "$.documentId");
        assertThat(put(JsonPath.read(body(reg), "$.upload.url"), text)).isEqualTo(200);
        complete(owner, doc).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("FILE_REJECTED"))
                .andExpect(jsonPath("$.reason").value("The file is not a PDF"));
        assertThat(store.inspect(key(doc, 1), 100)).isEmpty();
        assertThat(one("SELECT status FROM documents WHERE id = '" + doc + "'")).isEqualTo("FAILED");
        assertThat(one("SELECT count(*)::text FROM document_versions WHERE document_id = '" + doc + "'")).isEqualTo("0");
    }

    @Test
    void aDifferentFileThanRegisteredIsRejected() throws Exception {
        byte[] registered = pdf("registered content");
        byte[] other = pdf("Other content!!!!!");   // same length, different bytes
        assertThat(other).hasSameSizeAs(registered);
        MvcResult reg = register(owner, projectId, "swap.pdf", registered).andExpect(status().isCreated()).andReturn();
        UUID doc = id(reg, "$.documentId");
        assertThat(put(JsonPath.read(body(reg), "$.upload.url"), other)).isEqualTo(200);
        complete(owner, doc).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("FILE_REJECTED"))
                .andExpect(jsonPath("$.detail").value(containsString("SHA-256")));
    }

    @Test
    void thePresignedUrlAcceptsOnlyTheRegisteredTypeAndSize() throws Exception {
        byte[] pdf = pdf("signed headers");
        MvcResult reg = register(owner, projectId, "signed.pdf", pdf).andExpect(status().isCreated()).andReturn();
        String url = JsonPath.read(body(reg), "$.upload.url");
        assertThat(put(url, pdf, "text/html")).isEqualTo(403);
        byte[] longer = java.util.Arrays.copyOf(pdf, pdf.length + 10);
        assertThat(put(url, longer)).isEqualTo(403);
    }

    // ---- versions ---------------------------------------------------------------------------------------------

    @Test
    void aNewVersionFollowsTheSameFlowAndKeepsTheDocumentUsable() throws Exception {
        UUID doc = uploaded(owner, projectId, "v1.pdf", pdf("version one"));
        makeReady(doc);

        byte[] v2 = pdf("version two");
        MvcResult reg = postJson(owner, docPath(doc) + "/versions", upload("v2.pdf", v2))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.versionNo").value(2)).andReturn();
        assertThat(put(JsonPath.read(body(reg), "$.upload.url"), v2)).isEqualTo(200);
        complete(owner, doc).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("READY")).andExpect(jsonPath("$.versionNo").value(2));
        mvc.perform(owner.apply(get(docPath(doc) + "/status")))
                .andExpect(jsonPath("$.versionNo").value(2)).andExpect(jsonPath("$.jobStatus").value("QUEUED"));

        mvc.perform(owner.apply(get(docPath(doc) + "/content?version=1"))).andExpect(status().isOk());
        mvc.perform(owner.apply(get(docPath(doc) + "/content?version=2"))).andExpect(status().isOk());
        mvc.perform(owner.apply(get(docPath(doc) + "/content?version=3"))).andExpect(status().isNotFound());

        // The same bytes as an existing version are a duplicate.
        postJson(owner, docPath(doc) + "/versions", upload("again.pdf", v2)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_DOCUMENT"));
    }

    // ---- delete -----------------------------------------------------------------------------------------------

    @Test
    void deleteHidesAtOnceKeepsEvidenceAndPurgesLater() throws Exception {
        UUID doc = uploaded(owner, projectId, "cited.pdf", pdf("cited paper"));
        makeReady(doc);
        UUID chunk = chunkOfCurrentVersion(doc);
        UUID finding = jdbc.sql("""
                INSERT INTO research_findings (project_id, created_by_user_id, finding_type, category, statement,
                                               review_status, reviewed_by, reviewed_at)
                VALUES (:p, :u, 'SUPPORTED', 'METHOD', 'The method works in the field.', 'APPROVED', :u, now())
                RETURNING id
                """).param("p", projectId).param("u", owner.id()).query(UUID.class).single();
        jdbc.sql("""
                INSERT INTO finding_evidence (project_id, finding_id, chunk_id, relation, quote, quote_sha256,
                                              quote_located, page_number)
                VALUES (:p, :f, :c, 'SUPPORTS', 'works in the field', repeat('c', 64), true, 3)
                """).param("p", projectId).param("f", finding).param("c", chunk).update();

        // A run that names the document blocks deletion.
        TestAgents.seed(jdbc, catalog);
        UUID conversation = id(mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"agentId\":\"" + TestAgents.AGENT + "\",\"title\":\"t\"}"))
                .andExpect(status().isCreated()).andReturn(), "$.id");
        UUID run = id(mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/executions"))
                .header("Idempotency-Key", "doc-" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("agentId", TestAgents.AGENT,
                        "conversationId", conversation.toString(),
                        "input", Map.of("question", "What does this paper find about the method?",
                                "document_ids", List.of(doc.toString()))))))
                .andExpect(status().isAccepted()).andReturn(), "$.executionId");
        mvc.perform(owner.apply(delete(docPath(doc)))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCUMENT_IN_USE"));
        jdbc.sql("UPDATE agent_executions SET status = 'CANCELLED', finished_at = now() WHERE id = :e")
                .param("e", run).update();

        mvc.perform(owner.apply(delete(docPath(doc)))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("DELETING"))
                .andExpect(jsonPath("$.affectedFindings").value(1));

        // Gone from every read and from retrieval at once.
        mvc.perform(owner.apply(get(docPath(doc) + "/status"))).andExpect(status().isNotFound());
        mvc.perform(owner.apply(get(docPath(doc) + "/content"))).andExpect(status().isNotFound());
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/documents")))
                .andExpect(jsonPath("$.items.length()").value(0));
        assertThat(one("SELECT active::text FROM document_chunks WHERE id = '" + chunk + "'")).isEqualTo("false");
        assertThat(one("SELECT stale::text FROM research_findings WHERE id = '" + finding + "'")).isEqualTo("true");
        assertThat(one("SELECT (chunk_id IS NULL AND source_id IS NOT NULL)::text FROM finding_evidence"
                + " WHERE finding_id = '" + finding + "'")).isEqualTo("true");
        assertThat(one("SELECT count(*)::text FROM audit_log WHERE action = 'document.delete'"
                + " AND target_id = '" + doc + "'")).isEqualTo("1");
        assertThat(one("SELECT status FROM ingestion_jobs j JOIN document_versions v ON v.id = j.document_version_id"
                + " WHERE v.document_id = '" + doc + "'")).isEqualTo("CANCELLED");

        // The purge removes the file and the rows; the evidence stays as quoted text on the source.
        assertThat(store.inspect(key(doc, 1), 1000)).isPresent();
        assertThat(maintenance.purgeOnce()).isGreaterThanOrEqualTo(1);
        assertThat(store.inspect(key(doc, 1), 1000)).isEmpty();
        assertThat(one("SELECT count(*)::text FROM documents WHERE id = '" + doc + "'")).isEqualTo("0");
        assertThat(one("SELECT quote FROM finding_evidence WHERE finding_id = '" + finding + "'"))
                .isEqualTo("works in the field");
    }

    // ---- sweeper ----------------------------------------------------------------------------------------------

    @Test
    void uploadsNeverCompletedArePurgedAfterTheRetention() throws Exception {
        byte[] pdf = pdf("abandoned");
        MvcResult reg = register(owner, projectId, "abandoned.pdf", pdf).andExpect(status().isCreated()).andReturn();
        UUID doc = id(reg, "$.documentId");
        assertThat(put(JsonPath.read(body(reg), "$.upload.url"), pdf)).isEqualTo(200);
        jdbc.sql("UPDATE documents SET created_at = now() - interval '25 hours' WHERE id = :d").param("d", doc).update();
        jdbc.sql("UPDATE document_uploads SET created_at = now() - interval '25 hours' WHERE document_id = :d")
                .param("d", doc).update();

        assertThat(maintenance.sweepOnce()).isGreaterThanOrEqualTo(2);
        assertThat(one("SELECT count(*)::text FROM documents WHERE id = '" + doc + "'")).isEqualTo("0");
        assertThat(store.inspect(key(doc, 1), 1000)).isEmpty();
    }

    // ---- access -----------------------------------------------------------------------------------------------

    @Test
    void rolesAndIsolation() throws Exception {
        UUID doc = uploaded(owner, projectId, "shared.pdf", pdf("shared"));
        SignedIn viewer = TestUsers.signUp(mvc, "doc-viewer");
        SignedIn outsider = TestUsers.signUp(mvc, "doc-outsider");
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role) VALUES (:p, :u, 'VIEWER')")
                .param("p", projectId).param("u", viewer.id()).update();

        mvc.perform(viewer.apply(get("/api/v1/projects/" + projectId + "/documents"))).andExpect(status().isOk());
        mvc.perform(viewer.apply(get(docPath(doc) + "/status"))).andExpect(status().isOk());
        mvc.perform(viewer.apply(get(docPath(doc) + "/content"))).andExpect(status().isOk());
        register(viewer, projectId, "v.pdf", pdf("viewer")).andExpect(status().isForbidden());
        complete(viewer, doc).andExpect(status().isForbidden());
        mvc.perform(viewer.apply(delete(docPath(doc)))).andExpect(status().isForbidden());

        mvc.perform(outsider.apply(get(docPath(doc) + "/status"))).andExpect(status().isNotFound());
        mvc.perform(outsider.apply(get(docPath(doc) + "/content"))).andExpect(status().isNotFound());
        register(outsider, projectId, "o.pdf", pdf("outsider")).andExpect(status().isNotFound());

        // A document id from another project is not found in this one.
        UUID other = project(owner);
        mvc.perform(owner.apply(get("/api/v1/projects/" + other + "/documents/" + doc + "/status")))
                .andExpect(status().isNotFound());
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    /** A small but genuine-looking PDF whose content differs by {@code text}. */
    static byte[] pdf(String text) {
        return ("%PDF-1.7\n1 0 obj << /Type /Catalog >> endobj\n% " + text + "\n%%EOF\n")
                .getBytes(StandardCharsets.US_ASCII);
    }

    static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    static Map<String, Object> upload(String filename, byte[] bytes) throws Exception {
        return Map.of("filename", filename, "sizeBytes", bytes.length, "mimeType", "application/pdf",
                "sha256", sha(bytes));
    }

    static int put(String url, byte[] bytes) throws Exception {
        return put(url, bytes, "application/pdf");
    }

    static int put(String url, byte[] bytes, String contentType) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    ResultActions register(SignedIn user, UUID project, String filename, byte[] bytes) throws Exception {
        return postJson(user, "/api/v1/projects/" + project + "/documents", upload(filename, bytes));
    }

    ResultActions postJson(SignedIn user, String path, Map<String, Object> body) throws Exception {
        return mvc.perform(user.apply(post(path))
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)));
    }

    ResultActions complete(SignedIn user, UUID doc) throws Exception {
        return mvc.perform(user.apply(post(docPath(doc) + "/complete")));
    }

    /** Registered, uploaded and completed. */
    UUID uploaded(SignedIn user, UUID project, String filename, byte[] bytes) throws Exception {
        MvcResult reg = register(user, project, filename, bytes).andExpect(status().isCreated()).andReturn();
        UUID doc = id(reg, "$.documentId");
        assertThat(put(JsonPath.read(body(reg), "$.upload.url"), bytes)).isEqualTo(200);
        complete(user, doc).andExpect(status().isAccepted());
        return doc;
    }

    /** What U10's completion callback will do: the newest version becomes current and the document READY. */
    void makeReady(UUID doc) {
        jdbc.sql("""
                UPDATE documents SET status = 'READY', current_version_id =
                  (SELECT id FROM document_versions WHERE document_id = :d ORDER BY version_no DESC LIMIT 1)
                WHERE id = :d
                """).param("d", doc).update();
    }

    UUID chunkOfCurrentVersion(UUID doc) {
        return TestAgents.chunk(jdbc, projectId, doc, 3, "The method works in the field under real conditions.");
    }

    String docPath(UUID doc) {
        return "/api/v1/projects/" + projectId + "/documents/" + doc;
    }

    String key(UUID doc, int version) {
        return "projects/" + projectId + "/documents/" + doc + "/v" + version + ".pdf";
    }

    long streamLength() {
        Long n = redis.opsForStream().size(DocumentCommands.STREAM);
        return n == null ? 0 : n;
    }

    List<Map<Object, Object>> lastCommands() {
        List<MapRecord<String, Object, Object>> all = redis.opsForStream().read(
                StreamOffset.fromStart(DocumentCommands.STREAM));
        return all == null ? List.of() : all.stream().map(MapRecord::getValue).toList();
    }

    UUID project(SignedIn user) throws Exception {
        MvcResult r = mvc.perform(user.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"D " + UUID.randomUUID() + "\",\"researchTopic\":\"rice disease\"}"))
                .andExpect(status().isCreated()).andReturn();
        return id(r, "$.id");
    }

    String one(String sql) {
        return jdbc.sql(sql).query(String.class).single();
    }

    static String body(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString();
    }

    static UUID id(MvcResult r, String path) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), path));
    }
}
