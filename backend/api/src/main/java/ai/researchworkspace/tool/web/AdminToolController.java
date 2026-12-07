package ai.researchworkspace.tool.web;

import ai.researchworkspace.tool.domain.ToolManifest;
import ai.researchworkspace.tool.service.ToolCatalogService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal tool catalog administration (blueprint Ch.16.1). Requires a service token with {@code catalog:publish}. */
@RestController
@RequestMapping("/internal/v1/admin")
class AdminToolController {
    record PublishRequest(@NotEmpty List<ToolManifest> tools) {}

    record PublishResponse(int created, int updated, int unchanged) {}

    private final ToolCatalogService catalog;

    AdminToolController(ToolCatalogService catalog) {
        this.catalog = catalog;
    }

    @PostMapping("/tool-manifests")
    PublishResponse publish(@AuthenticationPrincipal Jwt caller, @Valid @RequestBody PublishRequest body) {
        Map<ToolManifest.Outcome, Integer> c = catalog.publish(body.tools(), caller.getSubject());
        return new PublishResponse(c.get(ToolManifest.Outcome.CREATED), c.get(ToolManifest.Outcome.UPDATED),
                c.get(ToolManifest.Outcome.UNCHANGED));
    }

    @PostMapping("/tools/{toolId}/enable")
    ResponseEntity<Void> enable(@AuthenticationPrincipal Jwt caller, @PathVariable String toolId) {
        catalog.setEnabled(toolId, true, caller.getSubject());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/tools/{toolId}/disable")
    ResponseEntity<Void> disable(@AuthenticationPrincipal Jwt caller, @PathVariable String toolId) {
        catalog.setEnabled(toolId, false, caller.getSubject());
        return ResponseEntity.noContent().build();
    }
}
