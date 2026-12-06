package ru.hse.vyshbuild.analysis.rules;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hse.vyshbuild.analysis.archive.ArchiveEntryInfo;
import ru.hse.vyshbuild.analysis.archive.ArchiveSnapshot;
import ru.hse.vyshbuild.contracts.report.CheckStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JavaProjectRulesTest {
    @ParameterizedTest
    @ValueSource(strings = {"pom.xml", "build.gradle", "build.gradle.kts"})
    @DisplayName("Maven и оба варианта Gradle распознаются в корне ZIP")
    void acceptsSupportedBuildDescriptors(String descriptor) {
        var project = view(descriptor, "src/main/java/example/Library.java");

        assertThat(project.root()).contains("");
        assertAllPassed(project);
    }

    @Test
    @DisplayName("Корень находится внутри вложенной обёртки, внешние файлы не смешиваются с проектом")
    void findsWrappedProject() {
        var project = view("README.md", "uploads/student/work/pom.xml",
                "uploads/student/work/src/main/java/example/Library.java", "other/Unrelated.java");

        assertThat(project.root()).contains("uploads/student/work");
        assertThat(project.javaSources()).extracting(ArchiveEntryInfo::path)
                .containsExactly("src/main/java/example/Library.java");
        assertAllPassed(project);
        assertThatThrownBy(() -> project.files().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("Независимые конфигурации не объединяются в один выдуманный проект")
    void rejectsAmbiguousRoots() {
        var project = view("one/pom.xml", "two/build.gradle", "two/src/main/java/Main.java");

        assertThat(project.root()).isEmpty();
        assertThat(project.candidateCount()).isEqualTo(2);
        assertStatus(new ProjectRootRule(), project, CheckStatus.FAILED);
    }

    @Test
    @DisplayName("Исходники соседнего каталога не подходят к чужому pom.xml")
    void doesNotMixSiblingSources() {
        var project = view("a/pom.xml", "ab/src/main/java/Main.java", "b/src/main/java/Other.java");

        assertThat(project.root()).contains("a");
        assertStatus(new JavaSourcesRule(), project, CheckStatus.FAILED);
    }

    @Test
    @DisplayName("README и каталог с именем pom.xml не заменяют конфигурацию сборки")
    void requiresDescriptorFile() {
        var project = JavaProjectView.from(new ArchiveSnapshot(List.of(
                new ArchiveEntryInfo("pom.xml", 0, true), file("README.md", 10), file("src/main/java/Main.java", 10)
        ), 100, 20));

        assertThat(project.root()).isEmpty();
        assertStatus(new ProjectRootRule(), project, CheckStatus.FAILED);
    }

    @Test
    @DisplayName("Пустой конфиг отклоняется; другой непустой поддерживаемый конфиг может его заменить")
    void requiresNonemptyRootDescriptor() {
        var empty = JavaProjectView.from(new ArchiveSnapshot(
                List.of(file("pom.xml", 0), file("src/main/java/Main.java", 10)), 100, 10
        ));
        assertStatus(new ProjectRootRule(), empty, CheckStatus.PASSED);
        assertStatus(new BuildDescriptorRule(), empty, CheckStatus.FAILED);
        assertStatus(new JavaSourcesRule(), empty, CheckStatus.PASSED);

        var alternative = JavaProjectView.from(new ArchiveSnapshot(List.of(
                file("pom.xml", 0), file("build.gradle.kts", 10), file("src/main/java/Main.java", 10)
        ), 100, 20));
        assertStatus(new BuildDescriptorRule(), alternative, CheckStatus.PASSED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Main.kt", "Main.JAVA", ".java"})
    @DisplayName("Не-Java файлы и пустое имя исходника не засчитываются")
    void requiresJavaExtension(String name) {
        assertStatus(new JavaSourcesRule(), view("pom.xml", "src/main/java/" + name), CheckStatus.FAILED);
    }

    @Test
    @DisplayName("Нулевой размер Java-файла не считается наличием исходников")
    void rejectsEmptyJavaFiles() {
        var project = JavaProjectView.from(new ArchiveSnapshot(
                List.of(file("pom.xml", 10), file("src/main/java/Main.java", 0)), 100, 10
        ));

        assertStatus(new JavaSourcesRule(), project, CheckStatus.FAILED);
    }

    @Test
    @DisplayName("Служебные каталоги и результаты сборки не подменяют исходники")
    void ignoresMetadataAndGeneratedFiles() {
        var project = view(
                "project/pom.xml", "__MACOSX/other/pom.xml", "__MACOSX/other/._Main.java",
                "project/.git/example/Main.java", "project/.gradle/example/Main.java",
                "project/.idea/example/Main.java", "project/node_modules/example/Main.java",
                "project/build/generated/src/main/java/Main.java", "project/target/generated-sources/Generated.java",
                "project/out/production/Other.java", "project/._Main.java", "project/.DS_Store"
        );

        assertThat(project.root()).contains("project");
        assertStatus(new JavaSourcesRule(), project, CheckStatus.FAILED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "target", "out"})
    @DisplayName("Java-пакеты с именами каталогов сборки внутри src сохраняются")
    void preservesPackageNames(String name) {
        assertAllPassed(view("pom.xml", "src/main/java/example/" + name + "/Tool.java"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "target", "out"})
    @DisplayName("Сгенерированный проект не может стать корнем анализа")
    void ignoresGeneratedRootCandidates(String output) {
        var project = view(output + "/copy/pom.xml", output + "/copy/src/main/java/Main.java");

        assertThat(project.root()).isEmpty();
        assertThat(project.candidateCount()).isZero();
        assertThat(project.files()).isEmpty();
        assertStatus(new ProjectRootRule(), project, CheckStatus.FAILED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "target", "out"})
    @DisplayName("Конфигурация сборки во вложенном каталоге результатов не создаёт кандидата")
    void ignoresNestedGeneratedDescriptors(String output) {
        var project = view("project/pom.xml", "project/src/main/java/Main.java",
                "project/" + output + "/copy/build.gradle", "project/" + output + "/copy/src/main/java/Generated.java");

        assertThat(project.root()).contains("project");
        assertThat(project.candidateCount()).isEqualTo(1);
        assertThat(project.files()).extracting(ArchiveEntryInfo::path)
                .containsExactly("pom.xml", "src/main/java/Main.java");
        assertAllPassed(project);
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "target", "out"})
    @DisplayName("Конфигурация в постороннем каталоге результатов не делает настоящий корень неоднозначным")
    void ignoresUnrelatedGeneratedDescriptors(String output) {
        var project = view("project/pom.xml", "project/src/main/java/Main.java",
                "other/" + output + "/copy/build.gradle.kts", "other/" + output + "/copy/src/main/java/Generated.java");

        assertThat(project.root()).contains("project");
        assertThat(project.candidateCount()).isEqualTo(1);
        assertThat(project.javaSources()).extracting(ArchiveEntryInfo::path).containsExactly("src/main/java/Main.java");
        assertAllPassed(project);
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "target", "out"})
    @DisplayName("Пакеты с именами каталогов сборки сохраняются и в исходниках вложенного модуля")
    void preservesModulePackageNames(String name) {
        var source = "library/src/main/java/example/" + name + "/Tool.java";
        var project = view("project/pom.xml", "project/library/pom.xml", "project/" + source);

        assertThat(project.root()).contains("project");
        assertThat(project.candidateCount()).isEqualTo(2);
        assertThat(project.mainSources()).extracting(ArchiveEntryInfo::path).containsExactly(source);
        assertAllPassed(project);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Main.java", "src/test/java/Test.java", "resources/Main.java"})
    @DisplayName("Одиночные файлы и только тестовые исходники не заменяют src/main/java")
    void requiresProductionLayout(String source) {
        var project = view("pom.xml", source);

        assertStatus(new JavaSourcesRule(), project, CheckStatus.PASSED);
        assertStatus(new SourceLayoutRule(), project, CheckStatus.FAILED);
    }

    @Test
    @DisplayName("Maven-модуль с собственной непустой конфигурацией поддерживается")
    void supportsMavenModule() {
        assertAllPassed(view("project/pom.xml", "project/library/pom.xml",
                "project/library/src/main/java/example/Library.java"));
    }

    @Test
    @DisplayName("Исходники вложенного Maven-модуля без его конфигурации не дают зелёный результат")
    void rejectsUnconfiguredMavenModule() {
        var project = view("pom.xml", "module/src/main/java/example/Library.java");

        assertStatus(new SourceLayoutRule(), project, CheckStatus.FAILED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"settings.gradle", "settings.gradle.kts"})
    @DisplayName("Gradle-модули могут наследовать корневую конфигурацию при наличии settings")
    void supportsInheritedGradleModules(String settings) {
        assertAllPassed(view("project/build.gradle.kts", "project/" + settings,
                "project/modules/library/src/main/java/example/Library.java"));
    }

    @Test
    @DisplayName("Без settings вложенный Gradle-модуль требует собственной конфигурации")
    void requiresModuleConfiguration() {
        assertStatus(new SourceLayoutRule(),
                view("build.gradle", "module/src/main/java/Main.java"), CheckStatus.FAILED);
        assertAllPassed(view("build.gradle", "module/build.gradle.kts", "module/src/main/java/Main.java"));
    }

    @Test
    @DisplayName("Пустые settings и конфигурация модуля не подтверждают его структуру")
    void rejectsEmptyModuleConfiguration() {
        var maven = JavaProjectView.from(new ArchiveSnapshot(List.of(
                file("pom.xml", 10), file("module/pom.xml", 0), file("module/src/main/java/Main.java", 10)
        ), 100, 20));
        var gradle = JavaProjectView.from(new ArchiveSnapshot(List.of(
                file("build.gradle", 10), file("settings.gradle", 0), file("module/src/main/java/Main.java", 10)
        ), 100, 20));

        assertStatus(new SourceLayoutRule(), maven, CheckStatus.FAILED);
        assertStatus(new SourceLayoutRule(), gradle, CheckStatus.FAILED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"src/test/resources", "src/main/resources"})
    @DisplayName("Вложенный пример проекта в test/resources не считается основным модулем")
    void ignoresNestedProjectFixturesAsProductionCode(String resources) {
        var project = view("build.gradle", "settings.gradle", resources + "/demo/build.gradle",
                resources + "/demo/src/main/java/Main.java");

        assertStatus(new SourceLayoutRule(), project, CheckStatus.FAILED);
    }

    private static JavaProjectView view(String... paths) {
        var files = Arrays.stream(paths).map(path -> file(path, 10)).toList();
        return JavaProjectView.from(new ArchiveSnapshot(files, 100, files.size() * 10L));
    }

    private static ArchiveEntryInfo file(String path, long size) {
        return new ArchiveEntryInfo(path, size, false);
    }

    private static void assertAllPassed(JavaProjectView project) {
        List.of(new ProjectRootRule(), new BuildDescriptorRule(), new JavaSourcesRule(), new SourceLayoutRule())
                .forEach(rule -> assertStatus(rule, project, CheckStatus.PASSED));
    }

    private static void assertStatus(BuildRule rule, JavaProjectView project, CheckStatus status) {
        var result = rule.evaluate(project);
        assertThat(result.code()).isEqualTo(rule.code());
        assertThat(result.status()).isEqualTo(status);
        assertThat(result.message()).isNotBlank().hasSizeLessThanOrEqualTo(2000);
    }
}
