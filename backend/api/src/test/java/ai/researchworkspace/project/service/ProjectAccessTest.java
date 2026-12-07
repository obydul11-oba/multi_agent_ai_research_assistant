package ai.researchworkspace.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.project.domain.Project.Status;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.repository.ProjectRepository;
import ai.researchworkspace.project.repository.ProjectRepository.Membership;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

class ProjectAccessTest {
    static final UUID USER = UUID.randomUUID();
    static final UUID PROJECT = UUID.randomUUID();

    ProjectRepository repo;
    AuditService audit;
    ProjectAccess access;

    @BeforeEach
    void setUp() {
        repo = mock(ProjectRepository.class);
        audit = mock(AuditService.class);
        access = new ProjectAccess(repo, audit);
    }

    @Test
    void nonMemberGets404AndTheDenialIsAuditedIndependently() {
        when(repo.membership(PROJECT, USER)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> access.require(USER, PROJECT, ProjectRole.VIEWER))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(404);
                    assertThat(e.code()).isEqualTo("NOT_FOUND");
                });
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).recordIndependently(event.capture());
        assertThat(event.getValue().outcome()).isEqualTo(AuditEvent.Outcome.DENIED);
        assertThat(event.getValue().detail()).containsEntry("reason", "not_member");
        verify(audit, never()).record(any());
    }

    /** The Ch.15.7 permission matrix: required role x actual role. */
    @ParameterizedTest(name = "{0} needs {1}: allowed={2}")
    @CsvSource({
            "VIEWER,VIEWER,true", "VIEWER,EDITOR,false", "VIEWER,OWNER,false",
            "EDITOR,VIEWER,true", "EDITOR,EDITOR,true", "EDITOR,OWNER,false",
            "OWNER,VIEWER,true", "OWNER,EDITOR,true", "OWNER,OWNER,true"})
    void roleMatrix(ProjectRole actual, ProjectRole required, boolean allowed) {
        when(repo.membership(PROJECT, USER)).thenReturn(Optional.of(new Membership(actual, Status.ACTIVE)));
        if (allowed) {
            assertThat(access.require(USER, PROJECT, required)).isEqualTo(actual);
        } else {
            assertThatThrownBy(() -> access.require(USER, PROJECT, required))
                    .isInstanceOfSatisfying(ApiException.class, e -> {
                        assertThat(e.status()).isEqualTo(403);
                        assertThat(e.code()).isEqualTo("INSUFFICIENT_ROLE");
                    });
        }
    }

    @Test
    void archivedProjectsAreReadableButNotWritable() {
        when(repo.membership(PROJECT, USER)).thenReturn(Optional.of(new Membership(ProjectRole.OWNER, Status.ARCHIVED)));
        assertThat(access.require(USER, PROJECT, ProjectRole.VIEWER)).isEqualTo(ProjectRole.OWNER);
        assertThatThrownBy(() -> access.requireActive(USER, PROJECT, ProjectRole.EDITOR))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("PROJECT_ARCHIVED");
                });
    }
}
