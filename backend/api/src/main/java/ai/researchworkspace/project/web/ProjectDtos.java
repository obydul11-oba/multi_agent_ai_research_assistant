package ai.researchworkspace.project.web;

import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.project.domain.Note;
import ai.researchworkspace.project.domain.Project;
import ai.researchworkspace.project.domain.ProjectCounts;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/** Request and response bodies of /api/v1/projects (blueprint Ch.20.4, Ch.20.11 notes). */
final class ProjectDtos {

    record CreateProjectRequest(
            @NotBlank @Size(max = Project.NAME_MAX) String name,
            @Size(max = Project.TOPIC_MAX) String researchTopic,
            @Size(max = Project.DOMAIN_MAX) String researchDomain,
            @Size(max = Project.DESCRIPTION_MAX) String description) {}

    /** Absent or null fields are unchanged; an empty string clears an optional field. */
    record UpdateProjectRequest(
            @Size(min = 1, max = Project.NAME_MAX) String name,
            @Size(max = Project.TOPIC_MAX) String researchTopic,
            @Size(max = Project.DOMAIN_MAX) String researchDomain,
            @Size(max = Project.DESCRIPTION_MAX) String description) {}

    record DeleteProjectRequest(@NotNull String confirmName) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ProjectResponse(UUID id, String name, String researchTopic, String researchDomain, String description,
                           String status, String role, long version, Instant createdAt, Instant updatedAt,
                           ProjectCounts counts) {
        static ProjectResponse of(Project p) {
            return of(p, null);
        }

        static ProjectResponse of(Project p, ProjectCounts counts) {
            return new ProjectResponse(p.id(), p.name(), p.researchTopic(), p.researchDomain(), p.description(),
                    p.status().name(), p.role().name(), p.version(), p.createdAt(), p.updatedAt(), counts);
        }
    }

    record ProjectStatusResponse(UUID id, String status) {}

    record ProjectDeletionResponse(String status, Instant purgeAfter) {}

    record CreateNoteRequest(
            @NotBlank @Size(max = Note.TITLE_MAX) String title,
            @NotNull @Size(max = Note.BODY_MAX) String body,
            Boolean visibleToAgents,
            UUID messageRefId) {}

    record UpdateNoteRequest(
            @Size(min = 1, max = Note.TITLE_MAX) String title,
            @Size(max = Note.BODY_MAX) String body,
            Boolean visibleToAgents) {}

    record NoteResponse(UUID noteId, UUID projectId, UUID authorId, String title, String body,
                        boolean visibleToAgents, UUID messageRefId, Instant createdAt, Instant updatedAt) {
        static NoteResponse of(Note n) {
            return new NoteResponse(n.id(), n.projectId(), n.authorId(), n.title(), n.body(), n.visibleToAgents(),
                    n.messageRefId(), n.createdAt(), n.updatedAt());
        }
    }

    record PageResponse<T>(List<T> items, String nextCursor) {
        static <S, T> PageResponse<T> of(Page<S> page, Function<S, T> mapper) {
            return new PageResponse<>(page.items().stream().map(mapper).toList(), page.nextCursor());
        }
    }

    private ProjectDtos() {}
}
