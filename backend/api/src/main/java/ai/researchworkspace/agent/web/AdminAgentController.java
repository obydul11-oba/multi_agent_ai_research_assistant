package ai.researchworkspace.agent.web;

import ai.researchworkspace.agent.domain.AgentManifest;
import ai.researchworkspace.agent.service.AgentCatalogService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal agent catalog administration (blueprint Ch.9.4, Ch.19.4 "POST /internal/v1/admin/agent-manifests").
 * Requires a service token with {@code catalog:publish}.
 */
@RestController
@RequestMapping("/internal/v1/admin")
class AdminAgentController {
    record PublishRequest(@NotEmpty List<AgentManifest> agents) {}

    record PublishResponse(List<AgentManifest.Result> results) {}

    record ActivateRequest(@NotBlank String version) {}

    record StateResponse(String agentId, boolean enabled, String version) {}

    private final AgentCatalogService catalog;

    AdminAgentController(AgentCatalogService catalog) {
        this.catalog = catalog;
    }

    @PostMapping("/agent-manifests")
    PublishResponse publish(@AuthenticationPrincipal Jwt caller, @Valid @RequestBody PublishRequest body) {
        return new PublishResponse(catalog.publish(body.agents(), caller.getSubject()));
    }

    @PostMapping("/agents/{agentId}/activate")
    StateResponse activate(@AuthenticationPrincipal Jwt caller, @PathVariable String agentId,
                           @Valid @RequestBody ActivateRequest body) {
        catalog.activate(agentId, body.version(), caller.getSubject());
        return new StateResponse(agentId, true, body.version());
    }

    @PostMapping("/agents/{agentId}/enable")
    ResponseEntity<Void> enable(@AuthenticationPrincipal Jwt caller, @PathVariable String agentId) {
        catalog.setEnabled(agentId, true, caller.getSubject());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/agents/{agentId}/disable")
    ResponseEntity<Void> disable(@AuthenticationPrincipal Jwt caller, @PathVariable String agentId) {
        catalog.setEnabled(agentId, false, caller.getSubject());
        return ResponseEntity.noContent().build();
    }
}
