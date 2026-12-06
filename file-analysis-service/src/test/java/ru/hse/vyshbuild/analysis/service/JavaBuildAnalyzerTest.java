package ru.hse.vyshbuild.analysis.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hse.vyshbuild.analysis.archive.ArchiveEntryInfo;
import ru.hse.vyshbuild.analysis.archive.ArchiveException;
import ru.hse.vyshbuild.analysis.archive.ArchiveReadException;
import ru.hse.vyshbuild.analysis.archive.ArchiveReader;
import ru.hse.vyshbuild.analysis.archive.ArchiveSnapshot;
import ru.hse.vyshbuild.analysis.config.AnalysisConfiguration;
import ru.hse.vyshbuild.analysis.rules.BuildDescriptorRule;
import ru.hse.vyshbuild.analysis.rules.BuildRule;
import ru.hse.vyshbuild.analysis.rules.BuildRuleCodes;
import ru.hse.vyshbuild.analysis.rules.JavaProjectView;
import ru.hse.vyshbuild.analysis.rules.JavaSourcesRule;
import ru.hse.vyshbuild.analysis.rules.ProjectRootRule;
import ru.hse.vyshbuild.analysis.rules.SourceLayoutRule;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JavaBuildAnalyzerTest {
    private final ArchiveReader reader = mock(ArchiveReader.class);

    @Test
    @DisplayName("Проверки возвращаются в стабильном порядке, результат неизменяем")
    void returnsOrderedChecks() {
        when(reader.inspect(any())).thenReturn(snapshot("pom.xml", "src/main/java/example/Library.java"));
        var source = new ByteArrayInputStream(new byte[0]);

        var results = defaults().analyze(source);

        assertThat(results).extracting(CheckResult::code).containsExactly(
                "ZIP_VALID", "PROJECT_ROOT", "BUILD_DESCRIPTOR", "JAVA_SOURCES", "SOURCE_LAYOUT"
        );
        assertThat(results).allSatisfy(result -> assertThat(result.status()).isEqualTo(CheckStatus.PASSED));
        assertThatThrownBy(results::clear).isInstanceOf(UnsupportedOperationException.class);
        verify(reader).inspect(source);
    }

    @ParameterizedTest
    @EnumSource(ArchiveException.Reason.class)
    @DisplayName("Непригодный ZIP даёт FAILED только для ZIP_VALID, остальные проверки пропускаются")
    void handlesRejectedArchive(ArchiveException.Reason reason) {
        when(reader.inspect(any())).thenThrow(new ArchiveException(reason, "internal details"));

        var results = defaults().analyze(new ByteArrayInputStream(new byte[0]));

        assertThat(results).hasSize(5);
        assertThat(results.getFirst().code()).isEqualTo(BuildRuleCodes.ZIP_VALID);
        assertThat(results.getFirst().status()).isEqualTo(CheckStatus.FAILED);
        assertThat(results.getFirst().message()).isNotBlank().doesNotContain("internal details");
        assertThat(results.subList(1, results.size()))
                .allSatisfy(result -> assertThat(result.status()).isEqualTo(CheckStatus.SKIPPED));
    }

    @Test
    @DisplayName("Неоднозначный корень блокирует зависимые проверки")
    void skipsChecksAfterRootFailure() {
        when(reader.inspect(any())).thenReturn(snapshot("one/pom.xml", "two/build.gradle", "two/src/main/java/Main.java"));

        var results = defaults().analyze(new ByteArrayInputStream(new byte[0]));

        assertThat(results).extracting(CheckResult::status).containsExactly(
                CheckStatus.PASSED, CheckStatus.FAILED, CheckStatus.SKIPPED, CheckStatus.SKIPPED, CheckStatus.SKIPPED
        );
    }

    @Test
    @DisplayName("Независимая проверка исходников выполняется даже при пустом конфиге сборки")
    void executesIndependentChecks() {
        when(reader.inspect(any())).thenReturn(new ArchiveSnapshot(List.of(
                new ArchiveEntryInfo("pom.xml", 0, false),
                new ArchiveEntryInfo("src/main/java/Main.java", 10, false)
        ), 100, 10));

        var results = defaults().analyze(new ByteArrayInputStream(new byte[0]));

        assertThat(results).extracting(CheckResult::status).containsExactly(
                CheckStatus.PASSED, CheckStatus.PASSED, CheckStatus.FAILED, CheckStatus.PASSED, CheckStatus.SKIPPED
        );
    }

    @Test
    @DisplayName("Технический сбой чтения не превращается в отрицательную оценку проекта")
    void propagatesTechnicalFailure() {
        var failure = new ArchiveReadException("source failed", new IOException("connection lost"));
        when(reader.inspect(any())).thenThrow(failure);

        assertThatThrownBy(() -> defaults().analyze(new ByteArrayInputStream(new byte[0]))).isSameAs(failure);
    }

    @Test
    @DisplayName("Исключение реализации правила не маскируется результатом FAILED")
    void propagatesRuleBug() {
        when(reader.inspect(any())).thenReturn(snapshot("pom.xml", "src/main/java/Main.java"));
        var rule = mock(BuildRule.class);
        when(rule.code()).thenReturn("X");
        when(rule.prerequisites()).thenReturn(List.of(BuildRuleCodes.ZIP_VALID));
        var failure = new IllegalStateException("rule bug");
        when(rule.evaluate(any())).thenThrow(failure);
        var analyzer = new JavaBuildAnalyzer(reader, List.of(rule));

        assertThatThrownBy(() -> analyzer.analyze(new ByteArrayInputStream(new byte[0]))).isSameAs(failure);
    }

    @Test
    @DisplayName("Новое правило подключается без изменения анализатора")
    void supportsAdditionalRule() {
        when(reader.inspect(any())).thenReturn(snapshot("pom.xml", "src/main/java/Library.java", "README.md"));
        var rules = new ArrayList<>(defaultRules());
        rules.add(new BuildRule() {
            @Override
            public String code() {
                return "README";
            }

            @Override
            public List<String> prerequisites() {
                return List.of(BuildRuleCodes.PROJECT_ROOT);
            }

            @Override
            public CheckResult evaluate(JavaProjectView project) {
                boolean present = project.files().stream().anyMatch(file -> file.path().equals("README.md"));
                return new CheckResult(code(), present ? CheckStatus.PASSED : CheckStatus.FAILED, "README проверен");
            }
        });

        var results = new JavaBuildAnalyzer(reader, rules).analyze(new ByteArrayInputStream(new byte[0]));

        assertThat(results).hasSize(6);
        assertThat(results.getLast()).isEqualTo(new CheckResult("README", CheckStatus.PASSED, "README проверен"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "ZIP_VALID"})
    @DisplayName("Пустые и зарезервированные коды правил запрещены")
    void rejectsInvalidRuleCode(String code) {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new JavaBuildAnalyzer(reader, List.of(rule(code, List.of(), new CheckResult("X", CheckStatus.PASSED, "OK")))));
    }

    @Test
    @DisplayName("Дублирование, длинные коды и неизвестные или поздние зависимости запрещены при создании")
    void validatesRuleConfiguration() {
        var normal = rule("X", List.of(), new CheckResult("X", CheckStatus.PASSED, "OK"));
        assertThatIllegalArgumentException().isThrownBy(() -> new JavaBuildAnalyzer(reader, List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> new JavaBuildAnalyzer(reader, List.of(normal, normal)));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new JavaBuildAnalyzer(reader, List.of(rule("a".repeat(129), List.of(), null))));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new JavaBuildAnalyzer(reader, List.of(rule("X", List.of("LATER"), null), normal)));
        assertThatIllegalArgumentException().isThrownBy(() -> new JavaBuildAnalyzer(reader, List.of(
                rule("EARLY", List.of("LATE"), null), rule("LATE", List.of(), null)
        )));
    }

    @ParameterizedTest
    @MethodSource("invalidResults")
    @DisplayName("Нарушение контракта правила считается ошибкой программы, а не неуспехом студента")
    void rejectsInvalidRuleResult(CheckResult invalid) {
        when(reader.inspect(any())).thenReturn(snapshot("pom.xml", "src/main/java/Main.java"));
        var analyzer = new JavaBuildAnalyzer(reader, List.of(rule("X", List.of(), invalid)));

        assertThatThrownBy(() -> analyzer.analyze(new ByteArrayInputStream(new byte[0])))
                .isInstanceOf(IllegalStateException.class);
    }

    static Stream<Arguments> invalidResults() {
        return Stream.of(
                Arguments.of((CheckResult) null),
                Arguments.of(new CheckResult("OTHER", CheckStatus.PASSED, "OK")),
                Arguments.of(new CheckResult("X", null, "OK")),
                Arguments.of(new CheckResult("X", CheckStatus.PASSED, " ")),
                Arguments.of(new CheckResult("X", CheckStatus.PASSED, "a".repeat(2001)))
        );
    }

    private JavaBuildAnalyzer defaults() {
        return new AnalysisConfiguration().javaBuildAnalyzer(reader);
    }

    private static List<BuildRule> defaultRules() {
        return List.of(new ProjectRootRule(), new BuildDescriptorRule(), new JavaSourcesRule(), new SourceLayoutRule());
    }

    private static BuildRule rule(String code, List<String> dependencies, CheckResult result) {
        return new BuildRule() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public List<String> prerequisites() {
                return dependencies;
            }

            @Override
            public CheckResult evaluate(JavaProjectView project) {
                return result;
            }
        };
    }

    private static ArchiveSnapshot snapshot(String... paths) {
        var entries = Arrays.stream(paths).map(path -> new ArchiveEntryInfo(path, 10, false)).toList();
        return new ArchiveSnapshot(entries, 100, entries.size() * 10L);
    }
}
