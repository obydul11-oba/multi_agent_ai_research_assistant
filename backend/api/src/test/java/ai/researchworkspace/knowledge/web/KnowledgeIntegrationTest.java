package ai.researchworkspace.knowledge.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.execution.service.ExecutionMaintenance;
import ai.researchworkspace.testsupport.FakeRuntime;
import ai.researchworkspace.testsupport.ServiceTokens;
import ai.researchworkspace.testsupport.TestAgents;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Knowledge Hub end to end (blueprint Ch.15, Ch.20.11, Ch.24, Ch.8.2): a completed run writes PROPOSED findings with
 * re-located, hashed evidence and the Ch.24.2 downgrades; review (approve, acknowledge, reject, edit, bulk) with
 * optimistic versions; sources; hybrid search with its lexical fallback; the internal context endpoint and the
 * rolling conversation summary.
 */
@IntegrationTest
class KnowledgeIntegrationTest {
    static final String RUNTIME = "Bearer " + ServiceTokens.agentRuntime();
    static final String GRANT = "X-Execution-Grant";
    static final String TEXT = "Convolutional networks detected rice blast with 94 percent accuracy on field images "
            + "collected across three irrigated seasons.";
    static final JsonMapper JSON = new JsonMapper();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AgentCatalogService catalog;
    @Autowired ExecutionMaintenance maintenance;

    SignedIn owner;
    UUID projectId;
    UUID doc;
    UUID chunk;
    UUID conversationId;

    @BeforeEach
    void setUp() throws Exception {
        FakeRuntime.reset();
        TestAgents.seed(jdbc, catalog);
        owner = TestUsers.signUp(mvc, "knowledge");
        MvcResult p = mvc.perform(owner.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Rice blast review\",\"researchTopic\":\"rice blast detection\"}"))
                .andExpect(status().isCreated()).andReturn();
        projectId = UUID.fromString(JsonPath.read(body(p), "$.id"));
        doc = TestAgents.document(jdbc, projectId, owner.id(), "READY");
        chunk = TestAgents.chunk(jdbc, projectId, doc, 3, TEXT);
        MvcResult c = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + TestAgents.AGENT + "\",\"title\":\"Detection accuracy\"}"))
                .andExpect(status().isCreated()).andReturn();
        conversationId = UUID.fromString(JsonPath.read(body(c), "$.id"));
    }

    // ---- findings written at completion ------------------------------------------------------------------------

    @Test
    void aCompletedRunWritesProposedFindingsWithCheckedEvidence() throws Exception {
        UUID run = completeRun();
        MvcResult list = mvc.perform(owner.apply(get(findings() + "?executionId=" + run)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(5)).andReturn();
        Map<String, Map<String, Object>> byStatement = byStatement(list);

        Map<String, Object> supported = byStatement.get("Networks reach 94 percent accuracy");
        assertThat(supported).containsEntry("findingType", "SUPPORTED").containsEntry("reviewStatus", "PROPOSED")
                .containsEntry("category", "GENERAL").containsEntry("version", 0);
        assertThat(byStatement.get("Networks were tested on ten crops")).containsEntry("findingType", "UNVERIFIED");
        assertThat(byStatement.get("Accuracy may hold in drier regions"))
                .containsEntry("findingType", "INTERPRETATION");
        assertThat(byStatement.get("Networks failed on field images"))
                .containsEntry("findingType", "UNVERIFIED").containsEntry("contradiction", true);
        assertThat(byStatement.get("Seasons do not change accuracy"))
                .containsEntry("findingType", "SUPPORTED");   // an UNCHECKED verdict does not downgrade

        mvc.perform(owner.apply(get(findings() + "/" + supported.get("findingId"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.evidence.length()").value(1))
                .andExpect(jsonPath("$.evidence[0].documentId").value(doc.toString()))
                .andExpect(jsonPath("$.evidence[0].chunkId").value(chunk.toString()))
                .andExpect(jsonPath("$.evidence[0].title").value("paper.pdf"))
                .andExpect(jsonPath("$.evidence[0].page").value(3))
                .andExpect(jsonPath("$.evidence[0].section").value("Results"))
                .andExpect(jsonPath("$.evidence[0].versionNo").value(1))
                .andExpect(jsonPath("$.evidence[0].current").value(true))
                .andExpect(jsonPath("$.evidence[0].quoteLocated").value(true))
                .andExpect(jsonPath("$.evidence[0].relation").value("SUPPORTS"))
                .andExpect(jsonPath("$.evidence[0].supportVerdict").value("SUPPORTS"))
                .andExpect(jsonPath("$.evidence[0].quoteSha256").value(org.hamcrest.Matchers.matchesPattern("[0-9a-f]{64}")));
        mvc.perform(owner.apply(get(findings() + "/" + byStatement.get("Networks were tested on ten crops")
                        .get("findingId"))))
                .andExpect(jsonPath("$.proposedType").value("SUPPORTED"))
                .andExpect(jsonPath("$.downgradeReason").value("QUOTE_NOT_LOCATED"))
                .andExpect(jsonPath("$.evidence[0].quoteLocated").value(false));
        mvc.perform(owner.apply(get(findings() + "?type=UNVERIFIED&reviewStatus=PROPOSED")))
                .andExpect(jsonPath("$.items.length()").value(2));
        mvc.perform(owner.apply(get(findings() + "?type=BOGUS"))).andExpect(status().isBadRequest());
        mvc.perform(owner.apply(get(findings() + "?limit=2"))).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty());
        // The completion event reports how many findings were written.
        assertThat(jdbc.sql("""
                SELECT payload->>'findingCount' FROM execution_events
                WHERE execution_id = :e AND payload->>'status' = 'COMPLETED'
                """).param("e", run).query(String.class).single()).isEqualTo("5");
    }

    // ---- document tools (U13) ----------------------------------------------------------------------------------

    @Test
    void theRuntimeReadsASelectedDocumentsChunksAndTablesWithinItsGrant() throws Exception {
        UUID table = TestAgents.chunk(jdbc, projectId, doc, 5, "Table 2: accuracy by season | dry | 91.0 |", "TABLE");
        UUID later = TestAgents.chunk(jdbc, projectId, doc, 14, "A passage far beyond the range.");
        UUID other = TestAgents.document(jdbc, projectId, owner.id(), "READY");
        TestAgents.chunk(jdbc, projectId, other, 1, "Another paper that was not selected.");
        UUID run = startAndQueue();
        String g = grant(claim(run));
        String base = "/internal/v1/executions/" + run + "/documents/";

        internal(get(base + doc + "/chunks?pageFrom=1&pageTo=10").header(GRANT, g))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("paper.pdf"))
                .andExpect(jsonPath("$.chunks.length()").value(2))
                .andExpect(jsonPath("$.chunks[0].chunk_id").value(chunk.toString()))
                .andExpect(jsonPath("$.chunks[0].page_start").value(3))
                .andExpect(jsonPath("$.chunks[1].chunk_id").value(table.toString()))
                .andExpect(jsonPath("$.chunks[1].chunk_type").value("TABLE"));
        internal(get(base + doc + "/chunks?types=TABLE").header(GRANT, g))
                .andExpect(status().isOk()).andExpect(jsonPath("$.chunks.length()").value(1))
                .andExpect(jsonPath("$.chunks[0].chunk_id").value(table.toString()));
        internal(get(base + doc + "/chunks").header(GRANT, g))
                .andExpect(jsonPath("$.chunks.length()").value(3))
                .andExpect(jsonPath("$.chunks[2].chunk_id").value(later.toString()));
        // At most 10 pages, ascending; known chunk types only.
        internal(get(base + doc + "/chunks?pageFrom=1&pageTo=11").header(GRANT, g)).andExpect(status().isBadRequest());
        internal(get(base + doc + "/chunks?pageFrom=5&pageTo=2").header(GRANT, g)).andExpect(status().isBadRequest());
        internal(get(base + doc + "/chunks?types=SECRET").header(GRANT, g)).andExpect(status().isBadRequest());
        // Only the execution's selected documents, only with a grant, only while the document is readable.
        internal(get(base + other + "/chunks").header(GRANT, g)).andExpect(status().isForbidden());
        internal(get(base + doc + "/chunks")).andExpect(status().isForbidden());
        jdbc.sql("UPDATE documents SET status = 'PROCESSING' WHERE id = :d").param("d", doc).update();
        internal(get(base + doc + "/chunks").header(GRANT, g)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DOCUMENT_NOT_READABLE"));
    }

    @Test
    void aReviewOutputIsRenderedWithItsMatrixAndPaperTitles() throws Exception {
        UUID run = startAndQueue();
        String g = grant(claim(run));
        Map<String, Object> output = Map.of("summary", "One paper reviewed.", "claims", List.of(),
                "limitations", List.of("1 of 2 matrix cells are 'not reported'."),
                "matrix", List.of(Map.of("document_id", doc.toString(), "cells", List.of(
                        Map.of("dimension", "dataset", "value", "field | images", "chunk_ids", List.of(chunk.toString())),
                        Map.of("dimension", "results", "value", "not reported")))),
                "paper_summaries", List.of(Map.of("document_id", doc.toString(), "summary", "Detects blast.")),
                "common_findings", List.of("Both use field images."),
                "disagreements", List.of(Map.of("topic", "Accuracy", "positions", List.of("A: high", "B: low"))));
        internal(post("/internal/v1/executions/" + run + "/attempts/1/result").header(GRANT, g)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("status", "COMPLETED", "output", output))))
                .andExpect(status().isOk());
        String md = jdbc.sql("SELECT rendered_markdown FROM execution_outputs WHERE execution_id = :e")
                .param("e", run).query(String.class).single();
        assertThat(md).contains("## Papers\n\n- **paper.pdf**: Detects blast.")
                .contains("| Document | dataset | results |\n|---|---|---|\n| paper.pdf | field \\| images | not reported |")
                .contains("## Common findings\n\n- Both use field images.")
                .contains("- **Accuracy**\n  - A: high\n  - B: low");
    }

    // ---- review -------------------------------------------------------------------------------------------------

    @Test
    void reviewApproveAcknowledgeRejectEditAndBulk() throws Exception {
        UUID run = completeRun();
        Map<String, Map<String, Object>> f = byStatement(mvc.perform(owner.apply(get(findings() + "?executionId=" + run)))
                .andReturn());
        String supported = id(f, "Networks reach 94 percent accuracy");
        String unverified = id(f, "Networks were tested on ten crops");
        String interpretation = id(f, "Accuracy may hold in drier regions");
        String contradicted = id(f, "Networks failed on field images");
        String unchecked = id(f, "Seasons do not change accuracy");

        // A viewer may read but not review.
        SignedIn viewer = TestUsers.signUp(mvc, "knowledge-viewer");
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role) VALUES (:p, :u, 'VIEWER')")
                .param("p", projectId).param("u", viewer.id()).update();
        mvc.perform(viewer.apply(get(findings()))).andExpect(status().isOk());
        review(viewer, supported, "approve", "{\"version\":0}").andExpect(status().isForbidden());

        // Approve with the current version; a stale version conflicts.
        review(owner, supported, "approve", "{\"version\":0,\"note\":\"checked the table\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.reviewStatus").value("APPROVED"))
                .andExpect(jsonPath("$.version").value(1));
        review(owner, supported, "reject", "{\"version\":0}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mvc.perform(owner.apply(get(findings() + "/" + supported)))
                .andExpect(jsonPath("$.reviewedBy").value(owner.id().toString()))
                .andExpect(jsonPath("$.reviewNote").value("checked the table"));

        // UNVERIFIED needs an acknowledgement and a note; the type is kept.
        review(owner, unverified, "approve", "{\"version\":0}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("ACK_REQUIRED"));
        review(owner, unverified, "approve", "{\"version\":0,\"acknowledgeUnverified\":true}")
                .andExpect(status().isUnprocessableContent());
        review(owner, unverified, "approve",
                "{\"version\":0,\"acknowledgeUnverified\":true,\"note\":\"keep as a lead\"}")
                .andExpect(status().isOk());
        mvc.perform(owner.apply(get(findings() + "/" + unverified)))
                .andExpect(jsonPath("$.findingType").value("UNVERIFIED"))
                .andExpect(jsonPath("$.unverifiedAcknowledged").value(true));

        // Reject; a rejected finding can be approved again later, but is never offered to agents meanwhile.
        review(owner, interpretation, "reject", "{\"version\":0,\"note\":\"overreach\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.reviewStatus").value("REJECTED"));

        // Editing an approved finding supersedes it; the new one keeps type and evidence, stays approved.
        MvcResult revised = review(owner, supported, "revise",
                "{\"version\":1,\"statement\":\"Networks reach 94 percent accuracy on field images\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.reviewStatus").value("APPROVED")).andReturn();
        String revisedId = JsonPath.read(body(revised), "$.findingId");
        mvc.perform(owner.apply(get(findings() + "/" + supported)))
                .andExpect(jsonPath("$.reviewStatus").value("SUPERSEDED"));
        mvc.perform(owner.apply(get(findings() + "/" + revisedId)))
                .andExpect(jsonPath("$.findingType").value("SUPPORTED"))
                .andExpect(jsonPath("$.supersedesId").value(supported))
                .andExpect(jsonPath("$.evidence.length()").value(1));
        review(owner, supported, "approve", "{\"version\":2}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_REVIEWABLE"));

        // Bulk approval only for SUPPORTED findings whose evidence all SUPPORTS: all or nothing.
        mvc.perform(owner.apply(post(findings() + "/bulk-approve")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"findingId\":\"" + unchecked + "\",\"version\":0},"
                                + "{\"findingId\":\"" + contradicted + "\",\"version\":0}]}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("BULK_NOT_ALLOWED"));
        assertThat(statusOf(unchecked)).isEqualTo("PROPOSED");

        // Audit trail.
        assertThat(jdbc.sql("SELECT action FROM audit_log WHERE actor_id = :u AND action LIKE 'finding.%' ORDER BY id")
                .param("u", owner.id().toString()).query(String.class).list())
                .containsExactly("finding.approve", "finding.approve", "finding.reject", "finding.edit");

        // The next run's context: approved findings only, rejected and superseded ones never.
        UUID next = startAndQueue();
        String g = grant(claim(next));
        MvcResult ctx = internal(get("/internal/v1/executions/" + next + "/context").header(GRANT, g))
                .andExpect(status().isOk()).andReturn();
        List<String> offered = JsonPath.read(body(ctx), "$.findings[*].findingId");
        assertThat(offered).containsExactlyInAnyOrder(revisedId, unverified);
        assertThat(JsonPath.<List<Object>>read(body(ctx), "$.findings[?(@.findingId == '" + revisedId
                + "')].quotes[0].page")).containsExactly(3);
    }

    @Test
    void bulkApprovalOfSupportedFindings() throws Exception {
        UUID run = completeRun();
        Map<String, Map<String, Object>> f = byStatement(mvc.perform(owner.apply(get(findings() + "?executionId=" + run)))
                .andReturn());
        String supported = id(f, "Networks reach 94 percent accuracy");
        mvc.perform(owner.apply(post(findings() + "/bulk-approve")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"findingId\":\"" + supported + "\",\"version\":0}],\"note\":\"ok\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].reviewStatus").value("APPROVED"));
        assertThat(statusOf(supported)).isEqualTo("APPROVED");
    }

    // ---- sources and search ---------------------------------------------------------------------------------------

    @Test
    void sourcesListAndInclusion() throws Exception {
        UUID source = jdbc.sql("""
                INSERT INTO project_sources (project_id, source_type, title, authors, publication_year, doi,
                    title_fingerprint, metadata)
                VALUES (:p, 'PAPER', 'Rice blast in irrigated fields', '["A. Rao", {"name": "B. Lee"}]', 2022,
                    '10.1234/x', 'rice blast in irrigated fields', '{"origin": "UPLOAD"}')
                RETURNING id
                """).param("p", projectId).query(UUID.class).single();
        String path = "/api/v1/projects/" + projectId + "/sources";
        mvc.perform(owner.apply(get(path))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sourceId").value(source.toString()))
                .andExpect(jsonPath("$.items[0].authors[1]").value("B. Lee"))
                .andExpect(jsonPath("$.items[0].year").value(2022))
                .andExpect(jsonPath("$.items[0].origin").value("UPLOAD"))
                .andExpect(jsonPath("$.items[0].inclusion").value("CANDIDATE"));
        mvc.perform(owner.apply(patch(path + "/" + source)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inclusion\":\"INCLUDED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.inclusion").value("INCLUDED"));
        mvc.perform(owner.apply(patch(path + "/" + source)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inclusion\":\"MAYBE\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(owner.apply(get(path + "?inclusion=INCLUDED"))).andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(owner.apply(get(path + "?inclusion=EXCLUDED"))).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(owner.apply(get(path + "/" + UUID.randomUUID()))).andExpect(status().isNotFound());
    }

    UUID source(String title, String doi, UUID duplicateOf) {
        return jdbc.sql("""
                INSERT INTO project_sources (project_id, source_type, title, doi, title_fingerprint, duplicate_of_id)
                VALUES (:p, 'PAPER', :t, :doi, lower(:t), :dup) RETURNING id
                """).param("p", projectId).param("t", title).param("doi", doi).param("dup", duplicateOf)
                .query(UUID.class).single();
    }

    @Test
    void mergeProposalsAreConfirmedOrDismissedByTheUser() throws Exception {
        String path = "/api/v1/projects/" + projectId + "/sources";
        UUID published = source("Deep rice models", "10.1000/journal.7", null);
        UUID preprint = source("Deep rice models (preprint)", null, published);
        UUID other = source("Deep rice models v2", null, published);
        mvc.perform(owner.apply(get(path + "/" + preprint))).andExpect(jsonPath("$.mergeStatus").value("PROPOSED"))
                .andExpect(jsonPath("$.duplicateOfId").value(published.toString()));
        mvc.perform(owner.apply(get(path + "/" + published))).andExpect(jsonPath("$.mergeStatus").doesNotExist());

        String merge = "{\"decision\":\"%s\"}";
        mvc.perform(owner.apply(post(path + "/" + preprint + "/merge")).contentType(MediaType.APPLICATION_JSON)
                        .content(merge.formatted("CONFIRM")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.mergeStatus").value("MERGED"))
                .andExpect(jsonPath("$.inclusion").value("EXCLUDED"));
        mvc.perform(owner.apply(post(path + "/" + preprint + "/merge")).contentType(MediaType.APPLICATION_JSON)
                        .content(merge.formatted("DISMISS")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_A_MERGE_PROPOSAL"));
        mvc.perform(owner.apply(post(path + "/" + other + "/merge")).contentType(MediaType.APPLICATION_JSON)
                        .content(merge.formatted("DISMISS")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.duplicateOfId").doesNotExist())
                .andExpect(jsonPath("$.mergeStatus").doesNotExist());
        mvc.perform(owner.apply(post(path + "/" + published + "/merge")).contentType(MediaType.APPLICATION_JSON)
                        .content(merge.formatted("CONFIRM")))
                .andExpect(status().isConflict());
        mvc.perform(owner.apply(post(path + "/" + published + "/merge")).contentType(MediaType.APPLICATION_JSON)
                        .content(merge.formatted("MAYBE")))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action LIKE 'source.merge.%' AND project_id = :p")
                .param("p", projectId).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void aCitedPassageIsReadableWithItsPageSectionAndDocument() throws Exception {
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/chunks/" + chunk)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value(TEXT))
                .andExpect(jsonPath("$.documentId").value(doc.toString()))
                .andExpect(jsonPath("$.pageStart").value(3))
                .andExpect(jsonPath("$.current").value(true));
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/chunks/" + UUID.randomUUID())))
                .andExpect(status().isNotFound());
        SignedIn stranger = TestUsers.signUp(mvc, "chunk-stranger");
        mvc.perform(stranger.apply(get("/api/v1/projects/" + projectId + "/chunks/" + chunk)))
                .andExpect(status().isNotFound());
    }

    @Test
    void searchAcrossPassagesFindingsAndNotesFallsBackToLexicalAndSaysSo() throws Exception {
        completeRun();
        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/notes")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Accuracy targets\",\"body\":\"We need 90 percent accuracy in the field.\"}"))
                .andExpect(status().isCreated());
        String path = "/api/v1/projects/" + projectId + "/knowledge/search";
        // The runtime answers 503 for embeddings: lexical only, flagged.
        MvcResult r = mvc.perform(owner.apply(post(path)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"accuracy\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.degraded").value(true)).andReturn();
        List<String> types = JsonPath.read(body(r), "$.items[*].type");
        assertThat(types).contains("PASSAGE", "FINDING", "NOTE");
        assertThat(JsonPath.<List<String>>read(body(r), "$.items[?(@.type == 'PASSAGE')].chunkId"))
                .containsExactly(chunk.toString());
        mvc.perform(owner.apply(post(path)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"accuracy\",\"types\":[\"NOTE\"]}"))
                .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].title")
                        .value("Accuracy targets"));
        mvc.perform(owner.apply(post(path)).contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"a\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(owner.apply(post(path)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"accuracy\",\"types\":[\"WEB\"]}"))
                .andExpect(status().isBadRequest());

        // With the runtime's vectors, the result is no longer degraded.
        FakeRuntime.reply(200, "{\"model\":\"fake-hash-1024-v1\",\"dimensions\":1024,\"vectors\":[" + vector() + "]}");
        mvc.perform(owner.apply(post(path)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"accuracy\",\"types\":[\"PASSAGE\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.degraded").value(false))
                .andExpect(jsonPath("$.embeddingModel").value("fake-hash-1024-v1"));
        assertThat(FakeRuntime.last().path()).isEqualTo("/internal/v1/embeddings");
    }

    // ---- internal: context, scoped search, summary ----------------------------------------------------------------

    @Test
    void contextEndpointOffersOnlyWhatAgentsMaySee() throws Exception {
        note("Visible note", "Prefer field studies.", true);
        note("Private note", "canary-hidden", false);
        UUID run = startAndQueue();
        String g = grant(claim(run));
        String path = "/internal/v1/executions/" + run + "/context";
        MvcResult r = internal(get(path).header(GRANT, g)).andExpect(status().isOk())
                .andExpect(jsonPath("$.project.name").value("Rice blast review"))
                .andExpect(jsonPath("$.project.researchTopic").value("rice blast detection"))
                .andExpect(jsonPath("$.notes.length()").value(1))
                .andExpect(jsonPath("$.notes[0].title").value("Visible note"))
                .andExpect(jsonPath("$.findings.length()").value(0))
                .andExpect(jsonPath("$.outputs.length()").value(0))
                .andExpect(jsonPath("$.conversation.summaryThroughSeq").value(0))
                .andExpect(jsonPath("$.omittedDocuments.length()").value(0))
                .andReturn();
        assertThat(body(r)).doesNotContain("canary-hidden");
        internal(get(path)).andExpect(status().isForbidden());
        mvc.perform(get(path).header(GRANT, g)).andExpect(status().isUnauthorized());
    }

    @Test
    void contextOffersCitableSourcesAndAWritingRunMayOnlyNameSourcesOfTheProject() throws Exception {
        UUID candidate = source("Older candidate paper", "CANDIDATE", null, "2026-01-01T00:00:00Z");
        UUID included = source("Included paper", "INCLUDED", null, "2026-01-02T00:00:00Z");
        source("Excluded paper", "EXCLUDED", null, "2026-01-03T00:00:00Z");
        source("Duplicate of the candidate", "CANDIDATE", candidate, "2026-01-04T00:00:00Z");
        jdbc.sql("UPDATE documents SET source_id = :s WHERE id = :d").param("s", candidate).param("d", doc).update();

        UUID run = startAndQueue();
        internal(get("/internal/v1/executions/" + run + "/context").header(GRANT, grant(claim(run))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sources.length()").value(2))
                .andExpect(jsonPath("$.sources[0].sourceId").value(included.toString()))
                .andExpect(jsonPath("$.sources[0].inclusion").value("INCLUDED"))
                .andExpect(jsonPath("$.sources[0].documentId").doesNotExist())
                .andExpect(jsonPath("$.sources[1].sourceId").value(candidate.toString()))
                .andExpect(jsonPath("$.sources[1].documentId").value(doc.toString()))
                .andExpect(jsonPath("$.sources[1].authors[0]").value("A. Rao"))
                .andExpect(jsonPath("$.sources[1].year").value(2022));

        // allowed_source_ids must name sources of this project (Ch.12.10).
        TestAgents.agent(jdbc, catalog, "test-writing", "writing", List.of("writing.draft"), List.of("DRAFT_WRITING"),
                "[]", "academic-writing");
        String start = "/api/v1/projects/" + projectId + "/executions";
        String writing = JsonPath.read(body(mvc.perform(owner.apply(post("/api/v1/projects/" + projectId
                        + "/conversations")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"test-writing\",\"title\":\"Abstract\"}"))
                .andExpect(status().isCreated()).andReturn()), "$.id");
        for (var c : List.of(Map.entry(UUID.randomUUID(), 400), Map.entry(included, 202))) {
            MvcResult r = mvc.perform(owner.apply(post(start)).header("Idempotency-Key", "k-" + UUID.randomUUID())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(JSON.writeValueAsString(Map.of("agentId", "test-writing", "conversationId", writing,
                                    "input", Map.of(
                                    "section_type", "ABSTRACT", "draft_text", "A short draft.",
                                    "allowed_source_ids", List.of(c.getKey().toString()))))))
                    .andExpect(status().is(c.getValue())).andReturn();
            if (c.getValue() == 400) {
                assertThat(body(r)).contains("sources not found in this project");
            }
        }
    }

    UUID source(String title, String inclusion, UUID duplicateOf, String createdAt) {
        return jdbc.sql("""
                INSERT INTO project_sources (project_id, source_type, title, authors, publication_year,
                    title_fingerprint, inclusion, duplicate_of_id, created_at)
                VALUES (:p, 'PAPER', :t, '["A. Rao"]', 2022, lower(:t), :i, :dup, cast(:at AS timestamptz))
                RETURNING id
                """).param("p", projectId).param("t", title).param("i", inclusion).param("dup", duplicateOf)
                .param("at", createdAt).query(UUID.class).single();
    }

    @Test
    void contextReportsUnreadableSelectedDocumentsAndRecentMessages() throws Exception {
        UUID failed = TestAgents.document(jdbc, projectId, owner.id(), "READY");
        for (int i = 1; i <= 8; i++) {
            mvc.perform(owner.apply(post("/api/v1/conversations/" + conversationId + "/messages"))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"message " + i + "\"}"))
                    .andExpect(status().isCreated());
        }
        UUID run = startAndQueue(Map.of("question", "How accurate is detection?",
                "document_ids", List.of(doc.toString(), failed.toString())));
        String g = grant(claim(run));
        // The second document's re-ingestion fails while the run is going.
        jdbc.sql("UPDATE documents SET status = 'FAILED' WHERE id = :d").param("d", failed).update();
        internal(get("/internal/v1/executions/" + run + "/context").header(GRANT, g)).andExpect(status().isOk())
                .andExpect(jsonPath("$.omittedDocuments.length()").value(1))
                .andExpect(jsonPath("$.omittedDocuments[0].documentId").value(failed.toString()))
                .andExpect(jsonPath("$.omittedDocuments[0].status").value("FAILED"))
                .andExpect(jsonPath("$.conversation.recent.length()").value(6))
                .andExpect(jsonPath("$.conversation.recent[5].content").value("message 8"))
                .andExpect(jsonPath("$.conversation.pending.length()").value(2))
                .andExpect(jsonPath("$.conversation.pending[0].seq").value(1));

        // The runtime folds the pending messages into the summary; only forward moves are stored.
        String summary = "/internal/v1/executions/" + run + "/attempts/1/conversation-summary";
        internal(post(summary).header(GRANT, g).contentType(MediaType.APPLICATION_JSON)
                .content("{\"throughSeq\":2,\"summary\":\"The user asked about accuracy twice.\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(true));
        internal(post(summary).header(GRANT, g).contentType(MediaType.APPLICATION_JSON)
                .content("{\"throughSeq\":1,\"summary\":\"older\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(false));
        internal(post(summary).header(GRANT, g).contentType(MediaType.APPLICATION_JSON)
                .content("{\"throughSeq\":99,\"summary\":\"beyond the last message\"}"))
                .andExpect(jsonPath("$.stored").value(false));
        internal(post(summary).header(GRANT, g).contentType(MediaType.APPLICATION_JSON)
                .content("{\"throughSeq\":3,\"summary\":\" \"}"))
                .andExpect(status().isBadRequest());
        internal(get("/internal/v1/executions/" + run + "/context").header(GRANT, g))
                .andExpect(jsonPath("$.conversation.summary").value("The user asked about accuracy twice."))
                .andExpect(jsonPath("$.conversation.summaryThroughSeq").value(2))
                .andExpect(jsonPath("$.conversation.pending.length()").value(0));

        // Scoped search: passages carry version, pages and score; unreadable documents come back as omitted;
        // a document outside the execution's selection is refused.
        String search = "/internal/v1/executions/" + run + "/knowledge/search";
        internal(post(search).header(GRANT, g).contentType(MediaType.APPLICATION_JSON)
                .content("{\"queries\":[\"rice blast accuracy\"],\"chunkTypes\":[\"TEXT\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passages[0].chunk_id").value(chunk.toString()))
                .andExpect(jsonPath("$.passages[0].version_no").value(1))
                .andExpect(jsonPath("$.passages[0].page_end").value(3))
                .andExpect(jsonPath("$.passages[0].chunk_type").value("TEXT"))
                .andExpect(jsonPath("$.passages[0].score").isNumber())
                .andExpect(jsonPath("$.omittedDocuments[0].documentId").value(failed.toString()));
        internal(post(search).header(GRANT, g).contentType(MediaType.APPLICATION_JSON)
                .content("{\"queries\":[\"rice\"],\"documentIds\":[\"" + UUID.randomUUID() + "\"]}"))
                .andExpect(status().isForbidden());
        internal(post(search).header(GRANT, g).contentType(MediaType.APPLICATION_JSON)
                .content("{\"queries\":[\"rice\"],\"chunkTypes\":[\"FIGURE\"]}"))
                .andExpect(status().isBadRequest());
        internal(post(search).header(GRANT, g).contentType(MediaType.APPLICATION_JSON)
                .content("{\"queries\":[\"rice\"],\"documentIds\":[\"" + doc + "\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.omittedDocuments.length()").value(0));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    /**
     * Runs one execution to COMPLETED with five claims: SUPPORTED + SUPPORTS, a quote that is not in the chunk, a
     * PARTIAL verdict, a CONTRADICTS verdict, and one without a verdict (UNCHECKED).
     */
    UUID completeRun() throws Exception {
        UUID run = startAndQueue();
        String g = grant(claim(run));
        String located = "detected rice blast with 94 percent accuracy";
        List<Map<String, Object>> claims = List.of(
                claim("Networks reach 94 percent accuracy", located),
                claim("Networks were tested on ten crops", "networks were tested on ten different crops"),
                claim("Accuracy may hold in drier regions", located),
                claim("Networks failed on field images", "accuracy on field images collected"),
                claim("Seasons do not change accuracy", "across three irrigated seasons"));
        Map<String, Object> output = Map.of("summary", "Detection is accurate in the field.", "claims", claims,
                "limitations", List.of(), "matrix", List.of());
        List<Map<String, Object>> checks = List.of(
                check(0, "SUPPORTS"), check(1, "SUPPORTS"), check(2, "PARTIAL"), check(3, "CONTRADICTS"));
        String result = JSON.writeValueAsString(Map.of("status", "COMPLETED", "output", output,
                "evidenceChecks", checks, "contextManifest", Map.of("chunkIds", List.of(chunk.toString()))));
        internal(post("/internal/v1/executions/" + run + "/attempts/1/result").header(GRANT, g)
                .contentType(MediaType.APPLICATION_JSON).content(result))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        return run;
    }

    Map<String, Object> claim(String statement, String quote) {
        return Map.of("statement", statement, "finding_type", "SUPPORTED",
                "evidence", List.of(Map.of("chunk_id", chunk.toString(), "quote", quote)));
    }

    static Map<String, Object> check(int claim, String verdict) {
        return Map.of("claimIndex", claim, "evidenceIndex", 0, "verdict", verdict,
                "verifier", Map.of("method", "test"));
    }

    UUID startAndQueue() throws Exception {
        return startAndQueue(Map.of("question", "How accurate is detection?", "document_ids", List.of(doc.toString())));
    }

    UUID startAndQueue(Map<String, Object> input) throws Exception {
        MvcResult r = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/executions"))
                        .header("Idempotency-Key", "k-" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("agentId", TestAgents.AGENT,
                                "conversationId", conversationId.toString(), "input", input))))
                .andExpect(status().isAccepted()).andReturn();
        maintenance.relayOnce();
        return UUID.fromString(JsonPath.read(body(r), "$.executionId"));
    }

    MvcResult claim(UUID run) throws Exception {
        return internal(post("/internal/v1/executions/" + run + "/attempts").contentType(MediaType.APPLICATION_JSON)
                .content("{\"workerId\":\"knowledge-test\"}")).andExpect(status().isCreated()).andReturn();
    }

    void note(String title, String text, boolean visible) throws Exception {
        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/notes")).contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("title", title, "body", text,
                                "visibleToAgents", visible))))
                .andExpect(status().isCreated());
    }

    ResultActions review(SignedIn user, String findingId, String action, String json) throws Exception {
        return mvc.perform(user.apply(post(findings() + "/" + findingId + "/" + action))
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions internal(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", RUNTIME));
    }

    String findings() {
        return "/api/v1/projects/" + projectId + "/findings";
    }

    String statusOf(String findingId) {
        return jdbc.sql("SELECT review_status FROM research_findings WHERE id = cast(:f AS uuid)")
                .param("f", findingId).query(String.class).single();
    }

    static Map<String, Map<String, Object>> byStatement(MvcResult list) throws Exception {
        List<Map<String, Object>> items = JsonPath.read(body(list), "$.items");
        Map<String, Map<String, Object>> out = new java.util.HashMap<>();
        items.forEach(i -> out.put((String) i.get("statement"), i));
        return out;
    }

    static String id(Map<String, Map<String, Object>> byStatement, String statement) {
        return (String) byStatement.get(statement).get("findingId");
    }

    static String grant(MvcResult claim) throws Exception {
        return JsonPath.read(body(claim), "$.grantToken");
    }

    static String vector() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 1024; i++) {
            sb.append(i == 0 ? "" : ",").append(i == 1 ? "1.0" : "0.0");
        }
        return sb.append("]").toString();
    }

    static String body(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString();
    }
}
