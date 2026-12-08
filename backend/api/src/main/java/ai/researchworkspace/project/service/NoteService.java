package ai.researchworkspace.project.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.project.domain.Note;
import ai.researchworkspace.project.domain.NoteHit;
import ai.researchworkspace.project.domain.ProjectErrorCodes;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.repository.NoteRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Project notes (blueprint Ch.20.11 notes, FR-14). Viewers read; editors write. Agents later read only notes with
 * {@code visibleToAgents = true} (Ch.15.2).
 */
@Service
public class NoteService {
    /** Fields to change; {@code null} leaves a field unchanged. */
    public record NotePatch(String title, String body, Boolean visibleToAgents) {}

    private final NoteRepository notes;
    private final ProjectAccess access;

    public NoteService(NoteRepository notes, ProjectAccess access) {
        this.notes = notes;
        this.access = access;
    }

    @Transactional
    public Note create(UUID userId, UUID projectId, String title, String body, Boolean visibleToAgents,
                       UUID messageRefId) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        if (messageRefId != null && !notes.messageExists(projectId, messageRefId)) {
            throw new ApiException(400, ProjectErrorCodes.INVALID_MESSAGE_REF,
                    "messageRefId does not refer to a message in this project");
        }
        return notes.insert(projectId, userId, ProjectService.required(title, "title", Note.TITLE_MAX),
                body(body), visibleToAgents == null || visibleToAgents, messageRefId);
    }

    @Transactional(readOnly = true)
    public Page<Note> list(UUID userId, UUID projectId, String cursor, Integer limit) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        int size = Page.limit(limit);
        List<Note> rows = notes.list(projectId, Cursor.decode(cursor), size);
        if (rows.size() <= size) {
            return new Page<>(rows, null);
        }
        List<Note> page = rows.subList(0, size);
        Note last = page.getLast();
        return new Page<>(page, new Cursor(last.updatedAt(), last.id()).encode());
    }

    @Transactional(readOnly = true)
    public Note get(UUID userId, UUID projectId, UUID noteId) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        return notes.find(projectId, noteId).orElseThrow(() -> ApiException.notFound("Note not found"));
    }

    @Transactional
    public Note update(UUID userId, UUID projectId, UUID noteId, NotePatch patch) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        Note current = notes.find(projectId, noteId).orElseThrow(() -> ApiException.notFound("Note not found"));
        String title = patch.title() == null ? current.title()
                : ProjectService.required(patch.title(), "title", Note.TITLE_MAX);
        String body = patch.body() == null ? current.body() : body(patch.body());
        boolean visible = patch.visibleToAgents() == null ? current.visibleToAgents() : patch.visibleToAgents();
        return notes.update(projectId, noteId, title, body, visible)
                .orElseThrow(() -> ApiException.notFound("Note not found"));
    }

    @Transactional
    public void delete(UUID userId, UUID projectId, UUID noteId) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        if (!notes.delete(projectId, noteId)) {
            throw ApiException.notFound("Note not found");
        }
    }

    // ---- for other modules (callers have already checked project access) -------------------------------------

    /** Notes matching a prepared tsquery (knowledge search, FR-10). */
    @Transactional(readOnly = true)
    public List<NoteHit> search(UUID projectId, String tsquery, int limit) {
        return notes.search(projectId, tsquery, limit);
    }

    /** Notes marked visible to agents, newest first (execution context, Ch.8.2). */
    @Transactional(readOnly = true)
    public List<Note> visibleToAgents(UUID projectId, int limit) {
        return notes.visibleToAgents(projectId, limit);
    }

    private static String body(String body) {
        String b = body == null ? "" : body;
        if (b.length() > Note.BODY_MAX) {
            throw ApiException.badRequest("body must be at most " + Note.BODY_MAX + " characters");
        }
        return b;
    }
}
