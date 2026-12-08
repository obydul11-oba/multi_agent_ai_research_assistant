package ai.researchworkspace.project.web;

import static ai.researchworkspace.common.web.Preconditions.etag;
import static ai.researchworkspace.common.web.Preconditions.optionalVersion;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.project.domain.Project;
import ai.researchworkspace.project.service.ProjectService;
import ai.researchworkspace.project.service.ProjectService.ProjectDetails;
import ai.researchworkspace.project.service.ProjectService.ProjectPatch;
import ai.researchworkspace.project.web.ProjectDtos.CreateProjectRequest;
import ai.researchworkspace.project.web.ProjectDtos.DeleteProjectRequest;
import ai.researchworkspace.project.web.ProjectDtos.ProjectDeletionResponse;
import ai.researchworkspace.project.web.ProjectDtos.PageResponse;
import ai.researchworkspace.project.web.ProjectDtos.ProjectResponse;
import ai.researchworkspace.project.web.ProjectDtos.ProjectStatusResponse;
import ai.researchworkspace.project.web.ProjectDtos.UpdateProjectRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** /api/v1/projects (blueprint Ch.20.4). Every {projectId} route is authorised by ProjectAccess in the service. */
@RestController
@RequestMapping("/api/v1/projects")
class ProjectController {
    private final ProjectService projects;

    ProjectController(ProjectService projects) {
        this.projects = projects;
    }

    @PostMapping
    ResponseEntity<ProjectResponse> create(@AuthenticationPrincipal AuthenticatedUser user,
                                           @Valid @RequestBody CreateProjectRequest body) {
        Project p = projects.create(user.id(), body.name(), body.researchTopic(), body.researchDomain(),
                body.description());
        return ResponseEntity.created(URI.create("/api/v1/projects/" + p.id())).eTag(etag(p.version()))
                .body(ProjectResponse.of(p));
    }

    @GetMapping
    PageResponse<ProjectResponse> list(@AuthenticationPrincipal AuthenticatedUser user,
                                       @RequestParam(required = false) Project.Status status,
                                       @RequestParam(required = false) String cursor,
                                       @RequestParam(required = false) Integer limit) {
        return PageResponse.of(projects.list(user.id(), status, cursor, limit), ProjectResponse::of);
    }

    @GetMapping("/{projectId}")
    ResponseEntity<ProjectResponse> get(@AuthenticationPrincipal AuthenticatedUser user,
                                        @PathVariable UUID projectId) {
        ProjectDetails d = projects.get(user.id(), projectId);
        return ResponseEntity.ok().eTag(etag(d.project().version())).body(ProjectResponse.of(d.project(), d.counts()));
    }

    @PatchMapping("/{projectId}")
    ResponseEntity<ProjectResponse> update(@AuthenticationPrincipal AuthenticatedUser user,
                                           @PathVariable UUID projectId,
                                           @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                           @Valid @RequestBody UpdateProjectRequest body) {
        Long version = optionalVersion(ifMatch);  // presence is enforced after authorisation
        Project p = projects.update(user.id(), projectId, version, new ProjectPatch(
                body.name(), body.researchTopic(), body.researchDomain(), body.description()));
        return ResponseEntity.ok().eTag(etag(p.version())).body(ProjectResponse.of(p));
    }

    @PostMapping("/{projectId}/archive")
    ProjectStatusResponse archive(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId) {
        Project p = projects.archive(user.id(), projectId);
        return new ProjectStatusResponse(p.id(), p.status().name());
    }

    @PostMapping("/{projectId}/unarchive")
    ProjectStatusResponse unarchive(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId) {
        Project p = projects.unarchive(user.id(), projectId);
        return new ProjectStatusResponse(p.id(), p.status().name());
    }

    @DeleteMapping("/{projectId}")
    ResponseEntity<ProjectDeletionResponse> delete(@AuthenticationPrincipal AuthenticatedUser user,
                                            @PathVariable UUID projectId,
                                            @Valid @RequestBody DeleteProjectRequest body) {
        ProjectService.Deletion d = projects.delete(user.id(), projectId, body.confirmName());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new ProjectDeletionResponse(d.status().name(), d.purgeAfter()));
    }
}
