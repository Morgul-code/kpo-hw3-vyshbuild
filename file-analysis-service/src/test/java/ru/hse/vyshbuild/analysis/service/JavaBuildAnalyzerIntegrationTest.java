package ru.hse.vyshbuild.analysis.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.hse.vyshbuild.analysis.archive.ArchiveReadException;
import ru.hse.vyshbuild.analysis.repository.BuildReportRepository;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.datasource.url=jdbc:h2:mem:java-build-analyzer-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE"
)
@ActiveProfiles("test")
class JavaBuildAnalyzerIntegrationTest {
    @TempDir
    private static Path directory;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("archive.temp-directory", () -> directory.resolve("spool").toString());
    }

    @Autowired
    private JavaBuildAnalyzer analyzer;

    @Autowired
    private BuildReportRegistry reports;

    @Autowired
    private BuildReportRepository repository;

    @AfterEach
    void cleanUp() throws IOException {
        repository.deleteAll();
        var spool = directory.resolve("spool");
        if (Files.exists(spool)) {
            try (var files = Files.list(spool)) {
                assertThat(files.toList()).isEmpty();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"pom.xml", "build.gradle", "build.gradle.kts"})
    @DisplayName("Настоящий ZIP проходит эвристику и сохраняется как PASSED без выполнения содержимого")
    void analyzesAndPersistsSupportedProject(String descriptor) throws IOException {
        var bytes = zip(Map.of(
                "submission/" + descriptor, "THIS CONTENT IS NOT EXECUTED OR SYNTAX CHECKED",
                "submission/src/main/java/example/Library.java", "THIS IS NOT COMPILED",
                "__MACOSX/._Library.java", "OS metadata"
        ));

        var checks = analyzer.analyze(new ByteArrayInputStream(bytes));
        var report = reports.create(request(), checks);

        assertThat(checks).hasSize(5).allSatisfy(check -> assertThat(check.status()).isEqualTo(CheckStatus.PASSED));
        assertThat(report.status()).isEqualTo(BuildStatus.PASSED);
        assertThat(report.successful()).isTrue();
        assertThat(reports.get(report.reportId()).checks()).containsExactlyElementsOf(checks);
        assertThat(directory.resolve("submission")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"build", "target", "out"})
    @DisplayName("ZIP с посторонними результатами сборки сохраняет настоящий корень и одноимённый Java-пакет")
    void ignoresGeneratedProjectButPreservesSourcePackage(String output) throws IOException {
        var checks = analyzer.analyze(new ByteArrayInputStream(zip(Map.of(
                "submission/pom.xml", "<project/>",
                "submission/src/main/java/example/" + output + "/Tool.java", "package example." + output + "; class Tool {}",
                "other/" + output + "/copy/build.gradle.kts", "generated build configuration",
                "other/" + output + "/copy/src/main/java/Generated.java", "generated source"
        ))));

        var report = reports.create(request(), checks);

        assertThat(checks).hasSize(5).allSatisfy(check -> assertThat(check.status()).isEqualTo(CheckStatus.PASSED));
        assertThat(report.status()).isEqualTo(BuildStatus.PASSED);
        assertThat(reports.get(report.reportId()).checks()).containsExactlyElementsOf(checks);
    }

    @Test
    @DisplayName("Непригодная структура даёт FAILED-отчёт с пояснениями, а не техническую ошибку")
    void recordsFailedProject() throws IOException {
        var checks = analyzer.analyze(new ByteArrayInputStream(zip(Map.of(
                "pom.xml", "<project/>", "src/test/java/Test.java", "class Test {}"
        ))));

        var report = reports.create(request(), checks);

        assertThat(report.status()).isEqualTo(BuildStatus.FAILED);
        assertThat(checks).extracting(CheckResult::status).containsExactly(
                CheckStatus.PASSED, CheckStatus.PASSED, CheckStatus.PASSED, CheckStatus.PASSED, CheckStatus.FAILED
        );
    }

    @Test
    @DisplayName("Повреждённый или опасный ZIP создаёт FAILED-отчёт с пропущенными зависимыми проверками")
    void recordsRejectedZip() throws IOException {
        var checks = analyzer.analyze(new ByteArrayInputStream(zip(Map.of("../escape.java", "untrusted"))));

        var report = reports.create(request(), checks);

        assertThat(report.status()).isEqualTo(BuildStatus.FAILED);
        assertThat(checks.getFirst().status()).isEqualTo(CheckStatus.FAILED);
        assertThat(checks.subList(1, checks.size()))
                .allSatisfy(check -> assertThat(check.status()).isEqualTo(CheckStatus.SKIPPED));
    }

    @Test
    @DisplayName("Сбой чтения не сохраняет ложный отрицательный отчёт")
    void doesNotPersistTechnicalFailure() {
        var source = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("source is unavailable");
            }
        };

        assertThatThrownBy(() -> {
            var checks = analyzer.analyze(source);
            reports.create(request(), checks);
        }).isInstanceOf(ArchiveReadException.class);

        assertThat(repository.count()).isZero();
    }

    private static AnalysisRequest request() {
        return new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), new SubmissionMetadata("student-1", "ДЗ-3"));
    }

    private static byte[] zip(Map<String, String> files) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
