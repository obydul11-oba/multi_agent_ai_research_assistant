package ai.researchworkspace.arch;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The OpenAPI contract names a schema after the record's simple name, so two public DTOs with the same name would be
 * merged into one schema and the generated client would get the wrong type. Internal and admin controllers are not
 * in the public contract and may reuse names; so may generic records, whose schema name includes the type argument.
 */
class PublicDtoNamesTest {

    @Test
    void public_web_records_have_unique_simple_names() {
        var classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("ai.researchworkspace");
        Map<String, List<String>> byName = classes.stream()
                .filter(c -> c.getRawSuperclass().map(s -> s.isEquivalentTo(Record.class)).orElse(false))
                .filter(c -> c.getPackageName().endsWith(".web"))
                .filter(c -> c.getTypeParameters().isEmpty())   // PageResponse<T> is named per type argument
                .filter(c -> c.getEnclosingClass().map(e -> !e.getSimpleName().startsWith("Internal")
                        && !e.getSimpleName().startsWith("Admin")).orElse(true))
                .collect(Collectors.groupingBy(JavaClass::getSimpleName,
                        Collectors.mapping(JavaClass::getName, Collectors.toList())));
        assertThat(byName.entrySet().stream().filter(e -> e.getValue().size() > 1).toList()).isEmpty();
    }
}
