package ai.researchworkspace.agent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.researchworkspace.agent.domain.AgentManifest;
import ai.researchworkspace.agent.domain.AgentView;
import ai.researchworkspace.agent.repository.AgentRepository;
import ai.researchworkspace.agent.repository.AgentRepository.VersionRef;
import ai.researchworkspace.agent.repository.VocabularyRepository;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.tool.service.ToolCatalogService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AgentCatalogServiceTest {
    static final String SHA = "a".repeat(64);

    AgentRepository repo;
    ToolCatalogService tools;
    MutableClock clock;
    AgentCatalogService service;

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-07T10:00:00Z");
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    static AgentManifest manifest(UnaryOperator<Map<String, Object>> edit) {
        Map<String, Object> f = new HashMap<>();
        f.put("id", "literature-review");
        f.put("version", "1.0.0");
        f.put("capabilities", List.of("literature.compare"));
        f.put("taskTypes", List.of("COMPARE_LITERATURE"));
        f.put("tools", Map.of("knowledge_search", 10));
        f.put("prerequisites", List.of(Map.<String, Object>of("type", "READY_DOCUMENTS", "minimum", 2,
                "severity", "REQUIRED")));
        f.put("sha", SHA);
        f = edit.apply(f);
        @SuppressWarnings("unchecked")
        AgentManifest m = new AgentManifest((String) f.get("id"), (String) f.get("version"), "Literature Review Agent",
                "Compares papers.", "Careful reviewer.", "Synthesise only what the passages state.",
                (List<String>) f.get("capabilities"), (List<String>) f.get("taskTypes"),
                (Map<String, Integer>) f.get("tools"), Map.of("model_alias", "reasoning"), Map.of("timeout_s", 600),
                (List<Map<String, Object>>) f.get("prerequisites"), Map.of("type", "object"),
                Map.of("type", "object"), (String) f.get("sha"));
        return m;
    }

    static AgentManifest set(String key, Object value) {
        return manifest(f -> { f.put(key, value); return f; });
    }

    @BeforeEach
    void setUp() {
        repo = mock(AgentRepository.class);
        tools = mock(ToolCatalogService.class);
        clock = new MutableClock();
        service = new AgentCatalogService(repo, new VocabularyRepository(), tools, mock(AuditService.class), clock);
        when(tools.existing(anyCollection())).thenReturn(Set.of("knowledge_search"));
        when(repo.findVersion("literature-review", "1.0.0")).thenReturn(Optional.empty());
    }

    @Test
    void publishesANewVersion() {
        var results = service.publish(List.of(manifest(f -> f)), "ci-publisher");
        assertThat(results).containsExactly(
                new AgentManifest.Result("literature-review", "1.0.0", AgentManifest.Outcome.CREATED));
        verify(repo).insertVersion(any());
        verify(repo).upsertAgent("literature-review", "Literature Review Agent", "Compares papers.");
    }

    @Test
    void republishingTheSameManifestIsHarmlessButChangingItIs409() {
        when(repo.findVersion("literature-review", "1.0.0"))
                .thenReturn(Optional.of(new VersionRef(UUID.randomUUID(), SHA)));
        assertThat(service.publish(List.of(manifest(f -> f)), "ci").getFirst().outcome())
                .isEqualTo(AgentManifest.Outcome.UNCHANGED);
        assertThatThrownBy(() -> service.publish(List.of(set("sha", "b".repeat(64))), "ci"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("VERSION_IMMUTABLE");
                });
        verify(repo, never()).insertVersion(any());
    }

    @Test
    void rejectsAnythingOutsideTheClosedVocabulary() {
        List<AgentManifest> bad = new ArrayList<>(List.of(
                set("capabilities", List.of("mind.reading")),
                set("taskTypes", List.of("TAKE_OVER")),
                set("tools", Map.of("shell_exec", 1)),
                set("tools", Map.of("knowledge_search", 0)),
                set("id", "Bad Id"),
                set("version", "1.0"),
                set("sha", "xyz"),
                set("capabilities", List.of()),
                set("prerequisites", List.of(Map.of("type", "MOON_PHASE", "minimum", 1, "severity", "REQUIRED"))),
                set("prerequisites", List.of(Map.of("type", "DATA_FILE", "minimum", 1, "severity", "REQUIRED",
                        "capability", "stats.compute"))),
                set("prerequisites", List.of(Map.of("type", "READY_DOCUMENTS", "minimum", 0, "severity", "REQUIRED")))));
        for (AgentManifest m : bad) {
            assertThatThrownBy(() -> service.publish(List.of(m), "ci"))
                    .as(m.toString())
                    .isInstanceOfSatisfying(ApiException.class, e -> {
                        assertThat(e.status()).isEqualTo(400);
                        assertThat(e.code()).isEqualTo("INVALID_MANIFEST");
                    });
        }
        verify(repo, never()).insertVersion(any());
    }

    @Test
    void duplicateManifestsInOneRequestAreRejected() {
        assertThatThrownBy(() -> service.publish(List.of(manifest(f -> f), manifest(f -> f)), "ci"))
                .isInstanceOf(ApiException.class).hasMessageContaining("duplicate");
    }

    @Test
    void enablingWithoutACurrentVersionIs409() {
        when(repo.exists("literature-review")).thenReturn(true);
        when(repo.currentVersionId("literature-review")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.setEnabled("literature-review", true, "ci"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("NO_CURRENT_VERSION"));
        when(repo.exists("ghost")).thenReturn(false);
        assertThatThrownBy(() -> service.setEnabled("ghost", false, "ci"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(404));
    }

    @Test
    void catalogIsCachedForSixtySecondsAndRefreshedOnChange() {
        AgentView view = new AgentView("literature-review", "LR", "d", "1.0.0", UUID.randomUUID(), List.of(),
                List.of(), Map.of("knowledge_search", 10, "web_search", 5), List.of(), Map.of());
        when(repo.enabledCatalog()).thenReturn(List.of(view));
        service.listEnabled();
        service.listEnabled();
        verify(repo, times(1)).enabledCatalog();
        clock.now = clock.now.plus(Duration.ofSeconds(61));
        service.listEnabled();
        verify(repo, times(2)).enabledCatalog();
        when(repo.findVersion("literature-review", "1.0.0"))
                .thenReturn(Optional.of(new VersionRef(UUID.randomUUID(), SHA)));
        when(repo.activate(any(), any())).thenReturn(true);
        service.activate("literature-review", "1.0.0", "ci");
        service.listEnabled();
        verify(repo, times(3)).enabledCatalog();

        assertThat(service.getEnabled("literature-review").outputSchemaId()).isEqualTo("literature-review/1");
        assertThatThrownBy(() -> service.getEnabled("nope")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.status()).isEqualTo(404));
        when(tools.enabledIds()).thenReturn(Set.of("knowledge_search"));
        assertThat(service.effectiveTools(view)).containsExactly(Map.entry("knowledge_search", 10));
    }

    @Test
    void activatingAnUnpublishedVersionIs404() {
        assertThatThrownBy(() -> service.activate("literature-review", "1.0.0", "ci"))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.code()).isEqualTo("AGENT_VERSION_NOT_FOUND"));
    }
}
