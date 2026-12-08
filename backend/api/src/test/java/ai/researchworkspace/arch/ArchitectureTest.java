package ai.researchworkspace.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Design rules enforced in CI (blueprint NFR-13, Ch.7.1; master prompt section 1.4).
 *
 * <p>Every module {@code ai.researchworkspace.<module>} uses four sub-packages:
 * {@code web} (presentation) -&gt; {@code service} (business) -&gt; {@code repository} (data), plus {@code domain}
 * for types every layer may use. Dependencies point downward only.
 */
@AnalyzeClasses(packages = "ai.researchworkspace", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule three_layers = layeredArchitecture().consideringOnlyDependenciesInLayers()
            .withOptionalLayers(true)
            .layer("Presentation").definedBy("ai.researchworkspace.*.web..")
            .layer("Business").definedBy("ai.researchworkspace.*.service..")
            .layer("Data").definedBy("ai.researchworkspace.*.repository..")
            .whereLayer("Presentation").mayNotBeAccessedByAnyLayer()
            .whereLayer("Business").mayOnlyBeAccessedByLayers("Presentation")
            .whereLayer("Data").mayOnlyBeAccessedByLayers("Business");

    @ArchTest
    static final ArchRule business_layer_has_no_http_types = noClasses()
            .that().resideInAPackage("ai.researchworkspace.*.service..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework.web..", "org.springframework.http..", "jakarta.servlet..")
            .because("the business layer must not know about HTTP");

    @ArchTest
    static final ArchRule business_layer_has_no_sql = noClasses()
            .that().resideInAPackage("ai.researchworkspace.*.service..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.jdbc..", "java.sql..")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("jakarta.persistence.EntityManager")
            .because("SQL belongs in the data layer");

    @ArchTest
    static final ArchRule domain_is_pure = noClasses()
            .that().resideInAPackage("ai.researchworkspace.*.domain..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "ai.researchworkspace.*.web..", "ai.researchworkspace.*.service..",
                    "ai.researchworkspace.*.repository..",
                    "org.springframework.web..", "org.springframework.http..", "org.springframework.jdbc..");

    @ArchTest
    static final ArchRule data_layer_makes_no_web_calls = noClasses()
            .that().resideInAPackage("ai.researchworkspace.*.repository..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web..", "jakarta.servlet..");

    @ArchTest
    static final ArchRule modules_free_of_cycles =
            slices().matching("ai.researchworkspace.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule common_depends_on_no_module = noClasses()
            .that().resideInAPackage("ai.researchworkspace.common..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "ai.researchworkspace.auth..", "ai.researchworkspace.user..", "ai.researchworkspace.project..",
                    "ai.researchworkspace.agent..", "ai.researchworkspace.recommendation..",
                    "ai.researchworkspace.execution..", "ai.researchworkspace.conversation..",
                    "ai.researchworkspace.document..", "ai.researchworkspace.knowledge..",
                    "ai.researchworkspace.tool..", "ai.researchworkspace.storage..", "ai.researchworkspace.data..")
            .allowEmptyShould(true);

    /** Ch.7.1: "execution knows about knowledge, never the reverse". */
    @ArchTest
    static final ArchRule knowledge_never_depends_on_execution = noClasses()
            .that().resideInAPackage("ai.researchworkspace.knowledge..")
            .should().dependOnClassesThat().resideInAPackage("ai.researchworkspace.execution..")
            .allowEmptyShould(true);

    /** Ch.7.1 "Must not": recommendation never starts executions; storage makes no authorisation decisions. */
    @ArchTest
    static final ArchRule recommendation_never_starts_executions = noClasses()
            .that().resideInAPackage("ai.researchworkspace.recommendation..")
            .should().dependOnClassesThat().resideInAPackage("ai.researchworkspace.execution..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule storage_makes_no_authorisation_decisions = noClasses()
            .that().resideInAPackage("ai.researchworkspace.storage..")
            .should().dependOnClassesThat().resideInAPackage("ai.researchworkspace.project..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule controllers_live_in_web = classes()
            .that().areAnnotatedWith(org.springframework.web.bind.annotation.RestController.class)
            .or().areAnnotatedWith(org.springframework.web.bind.annotation.RestControllerAdvice.class)
            .should().resideInAPackage("ai.researchworkspace.*.web..");

    @ArchTest
    static final ArchRule repositories_live_in_repository = classes()
            .that().areAnnotatedWith(org.springframework.stereotype.Repository.class)
            .should().resideInAPackage("ai.researchworkspace.*.repository..");

    @ArchTest
    static final ArchRule services_live_in_service = classes()
            .that().areAnnotatedWith(org.springframework.stereotype.Service.class)
            .should().resideInAPackage("ai.researchworkspace.*.service..");
}
