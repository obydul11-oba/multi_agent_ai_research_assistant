package ai.researchworkspace.conversation.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.testsupport.TestAgents;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Conversations (blueprint Ch.20.9): own threads only, ordered messages, attachments in the project. */
@IntegrationTest
class ConversationIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AgentCatalogService catalog;

    SignedIn owner;
    String projectId;

    @BeforeEach
    void setUp() throws Exception {
        TestAgents.seed(jdbc, catalog);
        owner = TestUsers.signUp(mvc, "conv");
        MvcResult p = mvc.perform(owner.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Conv project\"}")).andExpect(status().isCreated()).andReturn();
        projectId = JsonPath.read(p.getResponse().getContentAsString(), "$.id");
    }

    @Test
    void threadsAreVisibleOnlyToTheirCreator() throws Exception {
        String id = create(owner, TestAgents.AGENT, "Method comparison");
        mvc.perform(owner.apply(get("/api/v1/conversations/" + id))).andExpect(status().isOk())
                .andExpect(jsonPath("$.agentId").value(TestAgents.AGENT)).andExpect(jsonPath("$.messageCount").value(0));
        // A project editor sees their own list, not the owner's thread.
        SignedIn editor = TestUsers.signUp(mvc, "editor");
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role) VALUES (:p, :u, 'EDITOR')")
                .param("p", UUID.fromString(projectId)).param("u", editor.id()).update();
        mvc.perform(editor.apply(get("/api/v1/projects/" + projectId + "/conversations")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(editor.apply(get("/api/v1/conversations/" + id))).andExpect(status().isNotFound());
        mvc.perform(editor.apply(post("/api/v1/conversations/" + id + "/messages"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/conversations")))
                .andExpect(jsonPath("$.items[0].id").value(id));
    }

    @Test
    void agentMustBeEnabledAndTitleValid() throws Exception {
        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + TestAgents.DISABLED + "\",\"title\":\"x\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AGENT_UNAVAILABLE"));
        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"agentId\":\"" + TestAgents.AGENT + "\",\"title\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void messagesAreOrderedPagedAndAttachmentsMustBeInTheProject() throws Exception {
        String id = create(owner, TestAgents.AGENT, "Thread");
        for (int i = 1; i <= 3; i++) {
            mvc.perform(owner.apply(post("/api/v1/conversations/" + id + "/messages"))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"message " + i + "\"}"))
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.seq").value(i));
        }
        MvcResult first = mvc.perform(owner.apply(get("/api/v1/conversations/" + id + "/messages?limit=2")))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].content").value("message 1"))
                .andExpect(jsonPath("$.items[0].authorType").value("USER")).andReturn();
        String cursor = JsonPath.read(first.getResponse().getContentAsString(), "$.nextCursor");
        mvc.perform(owner.apply(get("/api/v1/conversations/" + id + "/messages?limit=2&cursor=" + cursor)))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].seq").value(3)).andExpect(jsonPath("$.nextCursor").doesNotExist());

        UUID doc = TestAgents.document(jdbc, UUID.fromString(projectId), owner.id(), "READY");
        mvc.perform(owner.apply(post("/api/v1/conversations/" + id + "/messages")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"see this\",\"attachments\":[{\"documentId\":\"" + doc + "\"}]}"))
                .andExpect(status().isCreated());
        mvc.perform(owner.apply(post("/api/v1/conversations/" + id + "/messages")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"x\",\"attachments\":[{\"documentId\":\"" + UUID.randomUUID() + "\"}]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(owner.apply(post("/api/v1/conversations/" + id + "/messages")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(owner.apply(get("/api/v1/conversations/" + id))).andExpect(jsonPath("$.messageCount").value(4));
    }

    String create(SignedIn user, String agent, String title) throws Exception {
        MvcResult r = mvc.perform(user.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + agent + "\",\"title\":\"" + title + "\"}"))
                .andExpect(status().isCreated()).andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.id");
    }
}
