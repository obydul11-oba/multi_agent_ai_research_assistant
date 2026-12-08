package ai.researchworkspace.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.storage.repository.ObjectStore;
import ai.researchworkspace.testsupport.TestDocuments;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** U21 (Ch.17.8, A12): a deleted project is purged after 30 days: files, then every row; the audit log stays. */
@IntegrationTest
class ProjectPurgeIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ProjectPurge purge;
    @Autowired ObjectStore store;

    UUID project(SignedIn user, String name) throws Exception {
        String body = mvc.perform(user.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"researchTopic\":\"rice blast\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    /** Rows referring to the project in every public table that has a project_id column. */
    long rowsOf(UUID projectId) {
        List<String> tables = jdbc.sql("""
                SELECT c.table_name FROM information_schema.columns c
                JOIN information_schema.tables t ON t.table_name = c.table_name AND t.table_schema = c.table_schema
                WHERE c.table_schema = 'public' AND c.column_name = 'project_id' AND t.table_type = 'BASE TABLE'
                  AND c.table_name <> 'audit_log'
                """).query(String.class).list();
        long n = jdbc.sql("SELECT count(*) FROM projects WHERE id = :p").param("p", projectId).query(Long.class).single();
        for (String t : tables) {
            n += jdbc.sql("SELECT count(*) FROM " + t + " WHERE project_id = :p").param("p", projectId)
                    .query(Long.class).single();
        }
        return n;
    }

    @Test
    void projectsPastTheWindowArePurgedWithTheirFilesOthersAreKept() throws Exception {
        SignedIn owner = TestUsers.signUp(mvc, "purge");
        UUID old = project(owner, "Old");
        UUID recent = project(owner, "Recent");
        UUID kept = project(owner, "Kept");
        for (UUID p : List.of(old, recent, kept)) {
            TestDocuments.upload(mvc, owner, p, null, "paper.pdf", TestDocuments.pdf("Rice blast " + p));
        }
        for (UUID p : List.of(old, recent)) {
            jdbc.sql("UPDATE projects SET status = 'PENDING_DELETION', deleted_at = now() WHERE id = :p")
                    .param("p", p).update();
        }
        jdbc.sql("UPDATE projects SET deleted_at = now() - interval '31 days' WHERE id = :p").param("p", old).update();
        jdbc.sql("UPDATE projects SET deleted_at = now() - interval '29 days' WHERE id = :p").param("p", recent).update();
        assertThat(rowsOf(old)).isGreaterThan(3);
        assertThat(store.deletePrefix("projects/" + UUID.randomUUID() + "/")).isZero();

        assertThat(purge.purgeOnce()).isEqualTo(1);

        assertThat(rowsOf(old)).isZero();
        assertThat(store.deletePrefix("projects/" + old + "/")).isZero();      // nothing left to delete
        assertThat(rowsOf(recent)).isGreaterThan(0);
        assertThat(rowsOf(kept)).isGreaterThan(0);
        assertThat(jdbc.sql("SELECT count(*) FROM documents WHERE project_id = :p").param("p", kept)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT detail->>'objects' FROM audit_log WHERE action = 'project.purged' "
                + "AND project_id = :p").param("p", old).query(String.class).single()).isEqualTo("1");
        assertThat(purge.purgeOnce()).isZero();
    }
}
