package ai.researchworkspace.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.db.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The committed public contract ({@code contracts/openapi/public.yaml}, Ch.28) matches what the API serves, so the
 * web client generated from it cannot drift. {@code UPDATE_CONTRACTS=true} rewrites it (scripts/export-openapi.sh).
 */
@IntegrationTest
class OpenApiContractTest {
    static final Path CONTRACT = Path.of("../../contracts/openapi/public.yaml");

    @Autowired MockMvc mvc;

    @Test
    void theCommittedContractMatchesTheServedDocument() throws Exception {
        String served = mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(served).contains("/api/v1/projects/{projectId}").doesNotContain("/internal/");
        if ("true".equals(System.getenv("UPDATE_CONTRACTS"))) {
            Files.writeString(CONTRACT, served, StandardCharsets.UTF_8);
        }
        assertThat(Files.exists(CONTRACT)).as("run scripts/export-openapi.sh").isTrue();
        assertThat(served).as("the API changed: run scripts/export-openapi.sh and regenerate the web client")
                .isEqualTo(Files.readString(CONTRACT, StandardCharsets.UTF_8));
    }
}
