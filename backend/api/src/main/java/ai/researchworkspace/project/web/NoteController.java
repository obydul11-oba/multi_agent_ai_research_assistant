package ai.researchworkspace.project.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.project.domain.Note;
import ai.researchworkspace.project.service.NoteService;
import ai.researchworkspace.project.service.NoteService.NotePatch;
import ai.researchworkspace.project.web.ProjectDtos.CreateNoteRequest;
import ai.researchworkspace.project.web.ProjectDtos.NoteResponse;
import ai.researchworkspace.project.web.ProjectDtos.PageResponse;
import ai.researchworkspace.project.web.ProjectDtos.UpdateNoteRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** /api/v1/projects/{projectId}/notes (blueprint Ch.20.11 "POST notes; GET lists, PATCH and DELETE on /notes/{noteId}"). */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/notes")
class NoteController {
    private final NoteService notes;

    NoteController(NoteService notes) {
        this.notes = notes;
    }

    @PostMapping
    ResponseEntity<NoteResponse> create(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                        @Valid @RequestBody CreateNoteRequest body) {
        Note n = notes.create(user.id(), projectId, body.title(), body.body(), body.visibleToAgents(),
                body.messageRefId());
        return ResponseEntity.created(URI.create("/api/v1/projects/" + projectId + "/notes/" + n.id()))
                .body(NoteResponse.of(n));
    }

    @GetMapping
    PageResponse<NoteResponse> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                    @RequestParam(required = false) String cursor,
                                    @RequestParam(required = false) Integer limit) {
        return PageResponse.of(notes.list(user.id(), projectId, cursor, limit), NoteResponse::of);
    }

    @GetMapping("/{noteId}")
    NoteResponse get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                     @PathVariable UUID noteId) {
        return NoteResponse.of(notes.get(user.id(), projectId, noteId));
    }

    @PatchMapping("/{noteId}")
    NoteResponse update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                        @PathVariable UUID noteId, @Valid @RequestBody UpdateNoteRequest body) {
        return NoteResponse.of(notes.update(user.id(), projectId, noteId,
                new NotePatch(body.title(), body.body(), body.visibleToAgents())));
    }

    @DeleteMapping("/{noteId}")
    ResponseEntity<Void> delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                @PathVariable UUID noteId) {
        notes.delete(user.id(), projectId, noteId);
        return ResponseEntity.noContent().build();
    }
}
