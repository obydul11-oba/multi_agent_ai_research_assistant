package ai.researchworkspace.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.project.domain.Project;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.repository.ProjectRepository;
import ai.researchworkspace.project.service.ProjectService.ProjectPatch;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProjectServiceTest {
    static final UUID USER = UUID.randomUUID();
    static final UUID PROJECT = UUID.randomUUID();

    ProjectRepository repo;
    ProjectAccess access;
    ProjectService service;

    static Project project(long version) {
        return new Project(PROJECT, USER, "Rice disease detection", "topic", null, null, Project.Status.ACTIVE,
                version, Instant.parse("2026-12-04T09:00:00Z"), Instant.parse("2026-12-04T09:00:00Z"),
                ProjectRole.OWNER);
    }

    @BeforeEach
    void setUp() {
        repo = mock(ProjectRepository.class);
        access = mock(ProjectAccess.class);
        service = new ProjectService(repo, access, mock(AuditService.class));
        when(repo.findForMember(PROJECT, USER)).thenReturn(Optional.of(project(0)));
    }

    @Test
    void createAddsOwnerMembershipAndTrimsFields() {
        when(repo.countOwned(USER)).thenReturn(0L);
        when(repo.insert(USER, "Rice", null, "CV", null)).thenReturn(PROJECT);
        service.create(USER, "  Rice ", "   ", " CV ", null);
        verify(repo).lockOwner(USER);
        verify(repo).insertMember(PROJECT, USER, ProjectRole.OWNER);
    }

    @Test
    void createEnforcesTheProjectLimit() {
        when(repo.countOwned(USER)).thenReturn((long) ProjectService.MAX_OWNED_PROJECTS);
        assertThatThrownBy(() -> service.create(USER, "x", null, null, null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PROJECT_LIMIT"));
        verify(repo, never()).insert(any(), anyString(), any(), any(), any());
    }

    @Test
    void updateWithoutVersionIs428AfterAuthorisation() {
        assertThatThrownBy(() -> service.update(USER, PROJECT, null, new ProjectPatch("New", null, null, null)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(428);
                    assertThat(e.code()).isEqualTo("PRECONDITION_REQUIRED");
                });
        verify(access).requireActive(USER, PROJECT, ProjectRole.EDITOR);
    }

    @Test
    void updateWithStaleVersionIs412() {
        assertThatThrownBy(() -> service.update(USER, PROJECT, 7L, new ProjectPatch("New", null, null, null)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(412);
                    assertThat(e.code()).isEqualTo("VERSION_CONFLICT");
                });
        verify(access).requireActive(USER, PROJECT, ProjectRole.EDITOR);
    }

    @Test
    void updateLosingAConcurrentRaceIs412() {
        when(repo.update(eq(PROJECT), eq(0L), anyString(), any(), any(), any())).thenReturn(false);
        assertThatThrownBy(() -> service.update(USER, PROJECT, 0L, new ProjectPatch("New", null, null, null)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(412));
    }

    @Test
    void updateKeepsUnsetFieldsAndClearsEmptyOnes() {
        when(repo.update(eq(PROJECT), eq(0L), anyString(), any(), any(), any())).thenReturn(true);
        service.update(USER, PROJECT, 0L, new ProjectPatch(null, "", "Agricultural CV", null));
        verify(repo).update(PROJECT, 0L, "Rice disease detection", null, "Agricultural CV", null);
    }

    @Test
    void deleteNeedsTheExactNameAndNoActiveExecutions() {
        assertThatThrownBy(() -> service.delete(USER, PROJECT, "rice disease detection"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(400);
                    assertThat(e.code()).isEqualTo("CONFIRMATION_MISMATCH");
                });
        when(repo.countActiveExecutions(PROJECT)).thenReturn(1L);
        assertThatThrownBy(() -> service.delete(USER, PROJECT, "Rice disease detection"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ACTIVE_EXECUTIONS"));
        verify(repo, never()).markPendingDeletion(any());
        verify(access, org.mockito.Mockito.times(2)).require(USER, PROJECT, ProjectRole.OWNER);
    }

    @Test
    void deleteReturnsAThirtyDayPurgeTime() {
        Instant deletedAt = Instant.parse("2026-12-04T09:00:00Z");
        when(repo.markPendingDeletion(PROJECT)).thenReturn(deletedAt);
        ProjectService.Deletion d = service.delete(USER, PROJECT, "Rice disease detection");
        assertThat(d.status()).isEqualTo(Project.Status.PENDING_DELETION);
        assertThat(d.purgeAfter()).isEqualTo(Instant.parse("2027-01-03T09:00:00Z"));
    }

    @Test
    void archiveIsOwnerOnlyAndRefusedWithActiveExecutions() {
        when(repo.countActiveExecutions(PROJECT)).thenReturn(2L);
        assertThatThrownBy(() -> service.archive(USER, PROJECT))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ACTIVE_EXECUTIONS"));
        verify(access).require(USER, PROJECT, ProjectRole.OWNER);
        verify(repo, never()).changeStatus(any(), any(), any());
    }

    @Test
    void listReturnsACursorOnlyWhenThereIsAnotherPage() {
        Instant base = Instant.parse("2026-12-04T09:00:00Z");
        List<Project> rows = IntStream.range(0, 3).mapToObj(i -> new Project(UUID.randomUUID(), USER, "p" + i, null,
                null, null, Project.Status.ACTIVE, 0, base.minus(Duration.ofMinutes(i)), base, ProjectRole.OWNER)).toList();
        when(repo.listForMember(eq(USER), any(), any(), anyInt())).thenReturn(rows);

        Page<Project> page = service.list(USER, null, null, 2);
        assertThat(page.items()).hasSize(2);
        assertThat(Cursor.decode(page.nextCursor())).isEqualTo(new Cursor(rows.get(1).createdAt(), rows.get(1).id()));

        when(repo.listForMember(eq(USER), any(), any(), anyInt())).thenReturn(rows.subList(0, 2));
        assertThat(service.list(USER, null, null, 2).nextCursor()).isNull();

        assertThatThrownBy(() -> service.list(USER, null, null, 101)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.list(USER, null, "%%%not-a-cursor", 2)).isInstanceOf(ApiException.class);
    }

    @Test
    void validationHelpers() {
        assertThatThrownBy(() -> ProjectService.required("   ", "name", 200)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> ProjectService.required("x".repeat(201), "name", 200)).isInstanceOf(ApiException.class);
        assertThat(ProjectService.optional("  ", "t", 10)).isNull();
        assertThat(ProjectService.optional(null, "t", 10)).isNull();
        assertThatThrownBy(() -> ProjectService.optional("x".repeat(11), "t", 10)).isInstanceOf(ApiException.class);
    }
}
