package ai.researchworkspace.document.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.document.service.IngestionService;
import ai.researchworkspace.knowledge.domain.Passage;
import ai.researchworkspace.knowledge.service.KnowledgeQueries;
import ai.researchworkspace.testsupport.ServiceTokens;
import ai.researchworkspace.testsupport.TestDocuments;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * The ingestion worker protocol through HTTP (blueprint Ch.15.3 steps 4-7, Ch.19.4, Ch.19.7, Ch.22): claim with
 * presigned URLs, progress and saved extraction, idempotent chunk batches, activation, retries, the lease reaper,
 * superseded attempts, a new version making old evidence stale, and validation.
 */
@IntegrationTest
class IngestionIntegrationTest {
    static final String RUNTIME = "Bearer " + ServiceTokens.agentRuntime();
    static final JsonMapper JSON = new JsonMapper();
    static final String MODEL = "test-model-v1";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired IngestionService ingestion;
    @Autowired KnowledgeQueries knowledge;

    SignedIn owner;
    UUID projectId;

    @BeforeEach
    void setUp() throws Exception {
        owner = TestUsers.signUp(mvc, "ingest");
        MvcResult r = mvc.perform(owner.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"I " + UUID.randomUUID() + "\",\"researchTopic\":\"rice\"}"))
                .andExpect(status().isCreated()).andReturn();
        projectId = UUID.fromString(JsonPath.read(r.getResponse().getContentAsString(), "$.id"));
    }

    // ---- happy path -------------------------------------------------------------------------------------------

    @Test
    void claimSaveExtractionStoreChunksAndActivate() throws Exception {
        byte[] pdf = TestDocuments.pdf("ingest me");
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "rice_blast.pdf", pdf);
        UUID job = jobOf(doc, 1);

        MvcResult claimed = claim(job).andExpect(status().isOk())
                .andExpect(jsonPath("$.attemptNo").value(1))
                .andExpect(jsonPath("$.projectId").value(projectId.toString()))
                .andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.stage").value("VALIDATE"))
                .andExpect(jsonPath("$.storedChunks").value(0))
                .andExpect(jsonPath("$.extraction.getUrl").isEmpty())
                .andReturn();
        String body = claimed.getResponse().getContentAsString();
        assertThat(TestDocuments.get(JsonPath.read(body, "$.sourceUrl")).body()).isEqualTo(pdf);
        claim(job).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("JOB_NOT_CLAIMABLE"));

        progress(job, 1, "EXTRACT", false).andExpect(status().isOk());
        assertThat(TestDocuments.put(JsonPath.read(body, "$.extraction.putUrl"),
                "{\"pages\":4}".getBytes(), "application/json")).isEqualTo(200);
        progress(job, 1, "CHUNK", true).andExpect(status().isOk());
        assertThat(one("SELECT extracted_text_key FROM document_versions WHERE document_id = '" + doc + "'"))
                .endsWith("/v1.extract.json");

        List<Map<String, Object>> batch = List.of(
                chunk(0, "ABSTRACT", "Abstract", 1, "We detect rice blast in field images.", 1),
                chunk(1, "TEXT", "Results", 3, "The detector reached high accuracy under field conditions.", 2),
                chunk(2, "REFERENCE", "References", 4, "Smith J. Rice blast detection. 2020. accuracy field", 3));
        chunks(job, 1, batch).andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(3));
        chunks(job, 1, batch).andExpect(status().isOk());   // idempotent by ordinal
        assertThat(one("SELECT count(*)::text FROM document_chunks c JOIN document_versions v"
                + " ON v.id = c.document_version_id WHERE v.document_id = '" + doc + "' AND NOT c.active")).isEqualTo("3");
        // Nothing is searchable before activation.
        assertThat(search("field accuracy")).isEmpty();

        Map<String, Object> metadata = Map.of("title", "Rice Blast Detection in the Field",
                "authors", List.of("A. Rahman", "B. Chen"), "year", 2025, "doi", "10.1234/RICE.2025.7",
                "abstract", "We detect rice blast in field images.");
        complete(job, 1, Map.of("outcome", "READY", "pageCount", 4, "chunkCount", 3, "embeddingModel", MODEL,
                "pipelineVersion", "test-1", "warnings", List.of(), "metadata", metadata))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.documentStatus").value("READY"));

        // Activation: current version, active chunks, document READY; references stay out of retrieval.
        assertThat(one("SELECT status || '|' || (current_version_id IS NOT NULL) FROM documents WHERE id = '"
                + doc + "'")).isEqualTo("READY|true");
        List<Passage> found = search("field accuracy");
        assertThat(found).extracting(Passage::text).anyMatch(c -> c.startsWith("The detector"))
                .noneMatch(c -> c.startsWith("Smith"));
        // The stored vector is used by semantic search.
        List<Passage> semantic = knowledge.search(projectId, null, null, List.of("zzz unmatched words"),
                List.of(vector(2)), MODEL, 5);
        assertThat(semantic).extracting(Passage::text).anyMatch(c -> c.startsWith("The detector"));

        // The uploaded paper's source carries the extracted metadata, still UNVERIFIED.
        assertThat(one("SELECT s.title || '|' || s.publication_year || '|' || s.doi || '|' || s.verification_status"
                + " || '|' || (s.metadata ->> 'abstract') FROM project_sources s JOIN documents d ON d.source_id = s.id"
                + " WHERE d.id = '" + doc + "'"))
                .isEqualTo("Rice Blast Detection in the Field|2025|10.1234/rice.2025.7|UNVERIFIED|"
                        + "We detect rice blast in field images.");

        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/documents/" + doc + "/status")))
                .andExpect(jsonPath("$.status").value("READY")).andExpect(jsonPath("$.stage").value("DONE"))
                .andExpect(jsonPath("$.jobStatus").value("SUCCEEDED")).andExpect(jsonPath("$.pageCount").value(4));

        // The job is finished: callbacks from its attempt are refused.
        chunks(job, 1, batch).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ATTEMPT_SUPERSEDED"));
    }

    @Test
    void partialWithWarningsIsShownOnTheStatus() throws Exception {
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "scan.pdf", TestDocuments.pdf("scan"));
        UUID job = jobOf(doc, 1);
        claim(job).andExpect(status().isOk());
        chunks(job, 1, List.of(chunk(0, "TEXT", null, 1, "Only the first page had text.", 1)))
                .andExpect(status().isOk());
        complete(job, 1, Map.of("outcome", "PARTIAL", "pageCount", 3, "chunkCount", 1, "embeddingModel", MODEL,
                "warnings", List.of("2 pages have no extractable text")))
                .andExpect(jsonPath("$.documentStatus").value("PARTIAL"));
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/documents/" + doc + "/status")))
                .andExpect(jsonPath("$.status").value("PARTIAL"))
                .andExpect(jsonPath("$.warnings[0]").value("2 pages have no extractable text"));
        // The library lists how many warnings each document has (Ch.21.2 #8 "Partial extraction").
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/documents")))
                .andExpect(jsonPath("$.items[0].documentId").value(doc.toString()))
                .andExpect(jsonPath("$.items[0].warningCount").value(1));
    }

    @Test
    void theWorkersDoiCheckBecomesTheUploadedPapersVerificationStatus() throws Exception {
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "checked.pdf", TestDocuments.pdf("checked"));
        UUID job = jobOf(doc, 1);
        claim(job).andExpect(status().isOk());
        chunks(job, 1, List.of(chunk(0, "TEXT", null, 1, "Checked paper text.", 1))).andExpect(status().isOk());
        Map<String, Object> metadata = Map.of("title", "Checked Paper", "doi", "10.1234/checked.1",
                "verification", Map.of("status", "MISMATCH", "registry", "Crossref",
                        "mismatches", List.of("first author: expected 'Rahman', registry has 'Chen'")));
        complete(job, 1, Map.of("outcome", "READY", "pageCount", 1, "chunkCount", 1, "embeddingModel", MODEL,
                "warnings", List.of(), "metadata", metadata)).andExpect(status().isOk());
        assertThat(one("SELECT s.verification_status || '|' || (s.verified_at IS NOT NULL) || '|'"
                + " || (s.metadata #>> '{verification,registry}') FROM project_sources s"
                + " JOIN documents d ON d.source_id = s.id WHERE d.id = '" + doc + "'"))
                .isEqualTo("MISMATCH|true|Crossref");
    }

    // ---- failures and retries ---------------------------------------------------------------------------------

    @Test
    void transientFailuresRetryThenFail() throws Exception {
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "flaky.pdf", TestDocuments.pdf("flaky"));
        UUID job = jobOf(doc, 1);
        for (int attempt = 1; attempt <= 3; attempt++) {
            jdbc.sql("UPDATE outbox_events SET published_at = now() WHERE aggregate_id = :j").param("j", job).update();
            claim(job).andExpect(status().isOk()).andExpect(jsonPath("$.attemptNo").value(attempt));
            complete(job, attempt, Map.of("outcome", "FAILED", "errorCode", "EMBEDDING_UNAVAILABLE",
                    "message", "timeout", "retryable", true))
                    .andExpect(jsonPath("$.jobStatus").value(attempt < 3 ? "QUEUED" : "FAILED"));
            if (attempt < 3) {   // a delayed INGEST command was written for the retry
                assertThat(one("SELECT count(*)::text FROM outbox_events WHERE aggregate_id = '" + job
                        + "' AND published_at IS NULL AND available_at > now()")).isEqualTo("1");
            }
        }
        assertThat(one("SELECT status FROM documents WHERE id = '" + doc + "'")).isEqualTo("FAILED");
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/documents/" + doc + "/status")))
                .andExpect(jsonPath("$.errorCode").value("EMBEDDING_UNAVAILABLE"))
                .andExpect(jsonPath("$.errorMessage").value(org.hamcrest.Matchers.startsWith(
                        "The document could not be processed")));   // never the internal "timeout"
    }

    @Test
    void aRejectedFileFailsAtOnceWithItsReason() throws Exception {
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "locked.pdf", TestDocuments.pdf("locked"));
        UUID job = jobOf(doc, 1);
        claim(job).andExpect(status().isOk());
        complete(job, 1, Map.of("outcome", "FAILED", "errorCode", "FILE_REJECTED",
                "message", "The PDF is encrypted", "retryable", false))
                .andExpect(jsonPath("$.jobStatus").value("FAILED"))
                .andExpect(jsonPath("$.documentStatus").value("FAILED"));
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/documents/" + doc + "/status")))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("FILE_REJECTED"))
                .andExpect(jsonPath("$.errorMessage").value("The PDF is encrypted"));
    }

    @Test
    void anExpiredLeaseIsReapedAndTheNextAttemptResumes() throws Exception {
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "slow.pdf", TestDocuments.pdf("slow"));
        UUID job = jobOf(doc, 1);
        claim(job).andExpect(status().isOk());
        progress(job, 1, "EMBED", true).andExpect(status().isOk());
        chunks(job, 1, List.of(chunk(0, "TEXT", "Intro", 1, "First passage.", 1),
                chunk(1, "TEXT", "Intro", 1, "Second passage.", 2))).andExpect(status().isOk());

        jdbc.sql("UPDATE ingestion_jobs SET lease_expires_at = now() - interval '1 second' WHERE id = :j")
                .param("j", job).update();
        assertThat(ingestion.reapOnce()).isGreaterThanOrEqualTo(1);
        assertThat(one("SELECT status || '|' || error_code || '|' || stage FROM ingestion_jobs WHERE id = '" + job
                + "'")).isEqualTo("QUEUED|LEASE_EXPIRED|EMBED");

        claim(job).andExpect(status().isOk()).andExpect(jsonPath("$.attemptNo").value(2))
                .andExpect(jsonPath("$.stage").value("EMBED"))
                .andExpect(jsonPath("$.storedChunks").value(2))
                .andExpect(jsonPath("$.storedEmbeddingModel").value(MODEL))
                .andExpect(jsonPath("$.extraction.getUrl").isNotEmpty());
        // The first attempt is superseded.
        progress(job, 1, "EMBED", false).andExpect(status().isConflict());
        chunks(job, 2, List.of(chunk(2, "TEXT", "Intro", 2, "Third passage.", 3))).andExpect(status().isOk());
        complete(job, 2, Map.of("outcome", "READY", "pageCount", 2, "chunkCount", 3, "embeddingModel", MODEL))
                .andExpect(jsonPath("$.documentStatus").value("READY"));
    }

    @Test
    void completionNeedsEveryChunk() throws Exception {
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "gap.pdf", TestDocuments.pdf("gap"));
        UUID job = jobOf(doc, 1);
        claim(job).andExpect(status().isOk());
        chunks(job, 1, List.of(chunk(0, "TEXT", null, 1, "a", 1), chunk(2, "TEXT", null, 1, "c", 3)))
                .andExpect(status().isOk());
        complete(job, 1, Map.of("outcome", "READY", "pageCount", 1, "chunkCount", 3, "embeddingModel", MODEL))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("CHUNKS_INCOMPLETE"));
        complete(job, 1, Map.of("outcome", "READY", "pageCount", 1, "chunkCount", 3, "embeddingModel", "other"))
                .andExpect(status().isUnprocessableContent());
    }

    // ---- versions and deletion --------------------------------------------------------------------------------

    @Test
    void aNewVersionBecomesCurrentAndOldEvidenceGoesStale() throws Exception {
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "paper.pdf", TestDocuments.pdf("v1"));
        UUID job1 = jobOf(doc, 1);
        claim(job1).andExpect(status().isOk());
        chunks(job1, 1, List.of(chunk(0, "TEXT", "Results", 2, "Version one says accuracy was 91 percent.", 1)))
                .andExpect(status().isOk());
        complete(job1, 1, Map.of("outcome", "READY", "pageCount", 2, "chunkCount", 1, "embeddingModel", MODEL))
                .andExpect(status().isOk());
        UUID oldChunk = UUID.fromString(one("SELECT c.id::text FROM document_chunks c JOIN document_versions v"
                + " ON v.id = c.document_version_id WHERE v.document_id = '" + doc + "' AND v.version_no = 1"));
        UUID finding = jdbc.sql("""
                INSERT INTO research_findings (project_id, created_by_user_id, finding_type, category, statement)
                VALUES (:p, :u, 'SUPPORTED', 'RESULT', 'Accuracy was 91 percent.') RETURNING id
                """).param("p", projectId).param("u", owner.id()).query(UUID.class).single();
        jdbc.sql("""
                INSERT INTO finding_evidence (project_id, finding_id, chunk_id, relation, quote, quote_sha256,
                                              quote_located)
                VALUES (:p, :f, :c, 'SUPPORTS', 'accuracy was 91 percent', repeat('d', 64), true)
                """).param("p", projectId).param("f", finding).param("c", oldChunk).update();

        TestDocuments.upload(mvc, owner, projectId, doc, "paper-v2.pdf", TestDocuments.pdf("v2"));
        UUID job2 = jobOf(doc, 2);
        claim(job2).andExpect(status().isOk()).andExpect(jsonPath("$.versionNo").value(2));
        chunks(job2, 1, List.of(chunk(0, "TEXT", "Results", 2, "Version two says accuracy was 93 percent.", 1)))
                .andExpect(status().isOk());
        complete(job2, 1, Map.of("outcome", "READY", "pageCount", 2, "chunkCount", 1, "embeddingModel", MODEL))
                .andExpect(jsonPath("$.documentStatus").value("READY"));

        assertThat(one("SELECT v.version_no::text FROM documents d JOIN document_versions v"
                + " ON v.id = d.current_version_id WHERE d.id = '" + doc + "'")).isEqualTo("2");
        assertThat(one("SELECT active::text FROM document_chunks WHERE id = '" + oldChunk + "'")).isEqualTo("false");
        assertThat(one("SELECT stale::text FROM research_findings WHERE id = '" + finding + "'")).isEqualTo("true");
        assertThat(search("accuracy percent")).extracting(Passage::text)
                .containsExactly("Version two says accuracy was 93 percent.");
        // The old evidence still resolves to its (inactive) chunk.
        assertThat(one("SELECT chunk_id::text FROM finding_evidence WHERE finding_id = '" + finding + "'"))
                .isEqualTo(oldChunk.toString());
    }

    @Test
    void deletingTheDocumentStopsTheWorker() throws Exception {
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "gone.pdf", TestDocuments.pdf("gone"));
        UUID job = jobOf(doc, 1);
        claim(job).andExpect(status().isOk());
        mvc.perform(owner.apply(delete("/api/v1/projects/" + projectId + "/documents/" + doc)))
                .andExpect(status().isAccepted());
        progress(job, 1, "EXTRACT", false).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ATTEMPT_SUPERSEDED"));
        claim(job).andExpect(status().isConflict());
    }

    // ---- validation and authentication ------------------------------------------------------------------------

    @Test
    void batchesAreValidatedAndOnlyTheRuntimeMayCall() throws Exception {
        UUID doc = TestDocuments.upload(mvc, owner, projectId, null, "v.pdf", TestDocuments.pdf("validate"));
        UUID job = jobOf(doc, 1);
        mvc.perform(post("/internal/v1/ingestion-jobs/" + job + "/claim").contentType(MediaType.APPLICATION_JSON)
                .content("{\"workerId\":\"w\"}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/v1/ingestion-jobs/" + job + "/claim")
                        .header("Authorization", "Bearer " + ServiceTokens.ciPublisher())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"workerId\":\"w\"}"))
                .andExpect(status().isForbidden());
        claim(job).andExpect(status().isOk());

        Map<String, Object> shortVector = new LinkedHashMap<>(chunk(0, "TEXT", null, 1, "x", 1));
        shortVector.put("embedding", List.of(0.1, 0.2));
        chunks(job, 1, List.of(shortVector)).andExpect(status().isBadRequest());
        chunks(job, 1, List.of(chunk(0, "POEM", null, 1, "x", 1))).andExpect(status().isBadRequest());
        chunks(job, 1, List.of(chunk(0, "TEXT", null, 0, "x", 1))).andExpect(status().isBadRequest());
        chunks(job, 1, List.of(chunk(0, "TEXT", null, 1, "x", 1), chunk(0, "TEXT", null, 1, "y", 2)))
                .andExpect(status().isBadRequest());
        progress(job, 1, "DANCE", false).andExpect(status().isBadRequest());
        complete(job, 1, Map.of("outcome", "MAYBE")).andExpect(status().isBadRequest());
        mvc.perform(post("/internal/v1/ingestion-jobs/" + UUID.randomUUID() + "/claim")
                .header("Authorization", RUNTIME).contentType(MediaType.APPLICATION_JSON)
                .content("{\"workerId\":\"w\"}")).andExpect(status().isNotFound());
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    UUID jobOf(UUID doc, int versionNo) {
        return UUID.fromString(one("SELECT j.id::text FROM ingestion_jobs j JOIN document_versions v"
                + " ON v.id = j.document_version_id WHERE v.document_id = '" + doc + "' AND v.version_no = "
                + versionNo));
    }

    ResultActions claim(UUID job) throws Exception {
        return mvc.perform(post("/internal/v1/ingestion-jobs/" + job + "/claim").header("Authorization", RUNTIME)
                .contentType(MediaType.APPLICATION_JSON).content("{\"workerId\":\"test-worker\"}"));
    }

    ResultActions progress(UUID job, int attempt, String stage, boolean extracted) throws Exception {
        return mvc.perform(post("/internal/v1/ingestion-jobs/" + job + "/progress").header("Authorization", RUNTIME)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(
                        Map.of("attemptNo", attempt, "stage", stage, "extracted", extracted))));
    }

    ResultActions chunks(UUID job, int attempt, List<Map<String, Object>> items) throws Exception {
        return mvc.perform(put("/internal/v1/ingestion-jobs/" + job + "/chunks").header("Authorization", RUNTIME)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(
                        Map.of("attemptNo", attempt, "embeddingModel", MODEL, "chunks", items))));
    }

    ResultActions complete(UUID job, int attempt, Map<String, Object> body) throws Exception {
        Map<String, Object> b = new LinkedHashMap<>(body);
        b.put("attemptNo", attempt);
        return mvc.perform(post("/internal/v1/ingestion-jobs/" + job + "/complete").header("Authorization", RUNTIME)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(b)));
    }

    static Map<String, Object> chunk(int ordinal, String type, String section, int page, String content, int axis) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("ordinal", ordinal);
        c.put("chunkType", type);
        c.put("sectionPath", section);
        c.put("pageStart", page);
        c.put("pageEnd", page);
        c.put("content", content);
        c.put("tokenCount", content.split("\\s+").length);
        c.put("locator", Map.of("pages", List.of(page)));
        c.put("embedding", vector(axis));
        return c;
    }

    /** A unit vector along one axis, so that each test chunk has a distinct direction. */
    static List<Double> vector(int axis) {
        List<Double> v = new ArrayList<>(Collections.nCopies(1024, 0.0));
        v.set(axis, 1.0);
        return v;
    }

    List<Passage> search(String query) {
        return knowledge.search(projectId, null, null, List.of(query), null, null, 10);
    }

    String one(String sql) {
        return jdbc.sql(sql).query(String.class).single();
    }
}
