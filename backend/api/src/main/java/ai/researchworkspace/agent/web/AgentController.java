package ai.researchworkspace.agent.web;

import ai.researchworkspace.agent.domain.AgentView;
import ai.researchworkspace.agent.service.AgentCatalogService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * /api/v1/agents (blueprint Ch.20.5): the catalog of enabled agents for any signed-in user.
 * Agents are global, not project data. System instructions are never returned.
 */
@RestController
@RequestMapping("/api/v1/agents")
class AgentController {
    record AgentSummary(String agentId, String name, String version, String description, List<String> capabilities) {}

    record AgentDetail(String agentId, String name, String version, String description, List<String> capabilities,
                       List<String> taskTypes, Map<String, Object> inputSchema, String outputSchemaId,
                       List<String> tools, List<Map<String, Object>> prerequisites) {}

    record Capability(String id, String label) {}

    record Capabilities(String agentId, List<Capability> capabilities) {}

    record Items<T>(List<T> items) {}

    private final AgentCatalogService catalog;

    AgentController(AgentCatalogService catalog) {
        this.catalog = catalog;
    }

    @GetMapping
    Items<AgentSummary> list() {
        return new Items<>(catalog.listEnabled().stream()
                .map(a -> new AgentSummary(a.agentId(), a.name(), a.version(), a.description(), a.capabilities()))
                .toList());
    }

    @GetMapping("/{agentId}")
    AgentDetail get(@PathVariable String agentId) {
        AgentView a = catalog.getEnabled(agentId);
        return new AgentDetail(a.agentId(), a.name(), a.version(), a.description(), a.capabilities(), a.taskTypes(),
                a.inputSchema(), a.outputSchemaId(), List.copyOf(catalog.effectiveTools(a).keySet()),
                a.prerequisites());
    }

    @GetMapping("/{agentId}/capabilities")
    Capabilities capabilities(@PathVariable String agentId) {
        AgentView a = catalog.getEnabled(agentId);
        Map<String, String> labels = catalog.vocabulary().capabilities();
        return new Capabilities(a.agentId(), a.capabilities().stream()
                .map(c -> new Capability(c, labels.getOrDefault(c, c))).toList());
    }
}
