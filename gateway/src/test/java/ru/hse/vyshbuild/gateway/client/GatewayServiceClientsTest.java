package ru.hse.vyshbuild.gateway.client;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.gateway.config.ServiceClientProperties;
import ru.hse.vyshbuild.gateway.support.TestBusinessServer;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GatewayServiceClientsTest {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final Instant TIME = Instant.parse("2026-12-06T12:00:00Z");
    private static final SubmissionMetadata META = new SubmissionMetadata("student-1", "ДЗ 3");

    @Test
    @DisplayName("Store: потоковая multipart-загрузка сохраняет имя UTF-8, MIME и фактический размер")
    void uploadsMultipartStream() throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 1024, 1024)) {
            var filename = "работа \"финал\".zip";
            var bytes = new byte[]{0, 1, 2, -1};
            var artifact = new ArtifactResponse(UUID.randomUUID(), filename, "application/zip", bytes.length, TIME);
            server.use(exchange -> {
                var body = exchange.getRequestBody().readAllBytes();
                var text = new String(body, StandardCharsets.UTF_8);
                assertThat(exchange.getRequestHeaders().getFirst("Content-Type")).startsWith("multipart/form-data;");
                assertThat(text).contains("name=\"file\"", "работа \\\"финал\\\".zip", "Content-Type: application/zip");
                TestBusinessServer.respond(exchange, 201, "application/json", MAPPER.writeValueAsBytes(artifact));
            });
            var source = new ByteArrayInputStream(bytes) {
                private boolean closed;

                @Override
                public void close() {
                    closed = true;
                }
            };

            assertThat(client.upload(new ArtifactUpload(filename, "application/zip", source))).isEqualTo(artifact);
            assertThat(source.closed).isFalse();
            assertThat(server.lastMethod()).isEqualTo("POST");
            assertThat(server.lastPath()).isEqualTo("/internal/artifacts");
            assertThat(server.calls()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Store: чтение метаданных и бинарного содержимого проверяет UUID и сохраняет байты")
    void readsMetadataAndContent() throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 1024, 1024)) {
            var id = UUID.randomUUID();
            var artifact = new ArtifactResponse(id, "work.zip", "application/zip", 3, TIME);
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/json",
                    MAPPER.writeValueAsBytes(artifact)));

            assertThat(client.metadata(id)).isEqualTo(artifact);
            assertThat(server.lastPath()).isEqualTo("/internal/artifacts/" + id);
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/octet-stream", new byte[]{1, 2, 3}));
            assertThat(client.withContent(id, GatewayServiceClientsTest::bytes)).containsExactly((byte) 1, (byte) 2, (byte) 3);
            assertThat(server.lastPath()).isEqualTo("/internal/artifacts/" + id + "/content");
        }
    }

    @Test
    @DisplayName("Store: пустая загрузка допустима, а превышение собственного лимита — локальная ошибка 413")
    void limitsUploadAndAcceptsEmptyFile() throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 4, 1024)) {
            var artifact = new ArtifactResponse(UUID.randomUUID(), "empty.zip", "application/octet-stream", 0, TIME);
            server.use(exchange -> {
                exchange.getRequestBody().readAllBytes();
                TestBusinessServer.respond(exchange, 201, "application/json", MAPPER.writeValueAsBytes(artifact));
            });
            assertThat(client.upload(new ArtifactUpload("empty.zip", null, new ByteArrayInputStream(new byte[0]))))
                    .isEqualTo(artifact);
            assertThatThrownBy(() -> client.upload(new ArtifactUpload("work.zip", null,
                    new ByteArrayInputStream(new byte[5]))))
                    .isInstanceOfSatisfying(ArtifactUploadException.class, exception ->
                            assertThat(exception.getCode()).isEqualTo(ErrorCode.PAYLOAD_TOO_LARGE));
        }
    }

    @Test
    @DisplayName("Store: сбой собственного входного потока не выдаётся за падение удалённого сервиса")
    void distinguishesLocalInputFailure() throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 1024, 1024)) {
            var input = new InputStream() {
                @Override
                public int read() throws IOException {
                    throw new IOException("local disk failed");
                }
            };
            assertThatThrownBy(() -> client.upload(new ArtifactUpload("work.zip", null, input)))
                    .isInstanceOfSatisfying(ArtifactUploadException.class, exception ->
                            assertThat(exception.getCode()).isEqualTo(ErrorCode.INTERNAL_ERROR));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("Store: лимит скачивания проверяется и по Content-Length, и по фактическим байтам")
    void limitsDownload(boolean chunked) throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 1024, 4)) {
            server.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, chunked ? 0 : 5);
                exchange.getResponseBody().write(new byte[5]);
            });

            assertRemote(() -> client.withContent(UUID.randomUUID(), GatewayServiceClientsTest::bytes),
                    RemoteService.STORE, ErrorCode.PAYLOAD_TOO_LARGE, false);
        }
    }

    @Test
    @DisplayName("Store: чужой UUID и неверный размер ответа загрузки не привязываются к сдаче")
    void rejectsWrongArtifactResponse() throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 1024, 1024)) {
            var wrong = new ArtifactResponse(UUID.randomUUID(), "work.zip", "application/zip", 99, TIME);
            server.use(exchange -> {
                exchange.getRequestBody().readAllBytes();
                TestBusinessServer.respond(exchange, exchange.getRequestMethod().equals("POST") ? 201 : 200,
                        "application/json", MAPPER.writeValueAsBytes(wrong));
            });

            assertRemote(() -> client.metadata(UUID.randomUUID()), RemoteService.STORE, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
            assertRemote(() -> client.upload(new ArtifactUpload("work.zip", "application/zip",
                    new ByteArrayInputStream(new byte[]{1}))), RemoteService.STORE, ErrorCode.DEPENDENCY_BAD_RESPONSE, true);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {200, 201})
    @DisplayName("Analyze: POST принимает новый и повторный отчёт, проверяя связь со сдачей")
    void startsAnalysis(int status) throws IOException {
        try (var server = new TestBusinessServer(); var client = analysis(server)) {
            var request = new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), META);
            var report = report(UUID.randomUUID(), request.submissionId(), request.artifactId(), META);
            server.use(exchange -> {
                assertThat(MAPPER.readValue(exchange.getRequestBody().readAllBytes(), AnalysisRequest.class)).isEqualTo(request);
                TestBusinessServer.respond(exchange, status, "application/json", MAPPER.writeValueAsBytes(report));
            });

            assertThat(client.analyze(request)).isEqualTo(report);
            assertThat(server.lastPath()).isEqualTo("/internal/analyses");
            assertThat(server.calls()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Analyze: GET по отчёту, сдаче и заданию использует правильные URL и возвращает DTO")
    void queriesReports() throws IOException {
        try (var server = new TestBusinessServer(); var client = analysis(server)) {
            var report = report(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), META);
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/json", MAPPER.writeValueAsBytes(report)));

            assertThat(client.report(report.reportId())).isEqualTo(report);
            assertThat(server.lastPath()).isEqualTo("/internal/reports/" + report.reportId());
            assertThat(client.findBySubmission(report.submissionId())).contains(report);
            assertThat(server.lastPath()).isEqualTo("/internal/submissions/" + report.submissionId() + "/report");
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/json",
                    MAPPER.writeValueAsBytes(List.of(report))));
            var reports = client.reportsByAssignment(META.assignmentId());
            assertThat(reports).containsExactly(report);
            assertThat(server.lastPath()).isEqualTo("/internal/assignments/ДЗ 3/reports");
            assertThatThrownBy(reports::clear).isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    @DisplayName("Analyze: только структурированный 404 означает отсутствие отчёта, а не сломанный прокси")
    void distinguishesMissingReportAndBadResponse() throws IOException {
        try (var server = new TestBusinessServer(); var client = analysis(server)) {
            server.use(exchange -> TestBusinessServer.respond(exchange, 404, "application/json",
                    error(ErrorCode.NOT_FOUND)));
            assertThat(client.findBySubmission(UUID.randomUUID())).isEmpty();
            server.use(exchange -> TestBusinessServer.respond(exchange, 404, "text/html", "<html>proxy error</html>".getBytes()));
            assertRemote(() -> client.findBySubmission(UUID.randomUUID()),
                    RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
            var inconsistent = new String(error(ErrorCode.NOT_FOUND), StandardCharsets.UTF_8)
                    .replace("\"status\":404", "\"status\":500");
            server.use(exchange -> TestBusinessServer.respond(exchange, 404, "application/json",
                    inconsistent.getBytes(StandardCharsets.UTF_8)));
            assertRemote(() -> client.findBySubmission(UUID.randomUUID()),
                    RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
        }
    }

    @Test
    @DisplayName("Analyze: несовпадающий ID, метаданные, дубликаты и ложный successful отклоняются")
    void validatesReportBindingsAndFlags() throws IOException {
        try (var server = new TestBusinessServer(); var client = analysis(server)) {
            var request = new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), META);
            var wrong = report(UUID.randomUUID(), request.submissionId(), UUID.randomUUID(), META);
            server.use(exchange -> {
                exchange.getRequestBody().readAllBytes();
                TestBusinessServer.respond(exchange, 201, "application/json", MAPPER.writeValueAsBytes(wrong));
            });
            assertRemote(() -> client.analyze(request), RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, true);
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/json", MAPPER.writeValueAsBytes(wrong)));
            assertRemote(() -> client.report(UUID.randomUUID()), RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
            assertRemote(() -> client.findBySubmission(UUID.randomUUID()), RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/json",
                    MAPPER.writeValueAsBytes(List.of(wrong, wrong))));
            assertRemote(() -> client.reportsByAssignment(META.assignmentId()),
                    RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
            var badFlag = MAPPER.writeValueAsString(wrong).replace("\"successful\":true", "\"successful\":false");
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/json", badFlag.getBytes(StandardCharsets.UTF_8)));
            assertRemote(() -> client.report(wrong.reportId()), RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
        }
    }

    @ParameterizedTest
    @CsvSource({"PASSED,FAILED", "FAILED,PASSED", "PASSED,SKIPPED"})
    @DisplayName("Analyze: противоречивый итог отклоняется во всех вариантах получения отчёта")
    void rejectsContradictoryReportStatus(BuildStatus status, CheckStatus checkStatus) throws IOException {
        try (var server = new TestBusinessServer(); var client = analysis(server)) {
            var request = new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), META);
            var report = new BuildReportResponse(UUID.randomUUID(), request.submissionId(), request.artifactId(), META,
                    TIME, status, List.of(new CheckResult("ZIP_VALID", checkStatus, "Проверка")));
            server.use(exchange -> {
                exchange.getRequestBody().readAllBytes();
                TestBusinessServer.respond(exchange, exchange.getRequestMethod().equals("POST") ? 201 : 200,
                        "application/json", MAPPER.writeValueAsBytes(report));
            });

            assertRemote(() -> client.analyze(request), RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, true);
            assertRemote(() -> client.report(report.reportId()), RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
            assertRemote(() -> client.findBySubmission(report.submissionId()),
                    RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/json",
                    MAPPER.writeValueAsBytes(List.of(report))));
            assertRemote(() -> client.reportsByAssignment(META.assignmentId()),
                    RemoteService.ANALYSIS, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
        }
    }

    @Test
    @DisplayName("Analyze: полностью пропущенные проверки допустимы только как FAILED-отчёт")
    void acceptsFailedReportWithAllChecksSkipped() throws IOException {
        try (var server = new TestBusinessServer(); var client = analysis(server)) {
            var report = new BuildReportResponse(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), META,
                    TIME, BuildStatus.FAILED, List.of(new CheckResult("ZIP_VALID", CheckStatus.SKIPPED, "Пропущена")));
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/json", MAPPER.writeValueAsBytes(report)));

            assertThat(client.report(report.reportId())).isEqualTo(report);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("POST не повторяется автоматически даже при 503 с Retry-After: 0")
    void neverAutomaticallyRetriesPosts(boolean analyze) throws IOException {
        try (var server = new TestBusinessServer(); var store = store(server, 1024, 1024); var analysis = analysis(server)) {
            server.use(exchange -> {
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Retry-After", "0");
                TestBusinessServer.respond(exchange, 503, "application/json", error(ErrorCode.SERVICE_BUSY));
            });

            assertRemote(() -> {
                if (analyze) {
                    analysis.analyze(new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), META));
                } else {
                    store.upload(new ArtifactUpload("work.zip", null, new ByteArrayInputStream(new byte[]{1})));
                }
            }, analyze ? RemoteService.ANALYSIS : RemoteService.STORE, ErrorCode.SERVICE_BUSY, false);
            assertThat(server.calls()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Имена для multipart и идентификаторы для пути проверяются до HTTP")
    void validatesLocalInput() throws IOException {
        assertThatIllegalArgumentException().isThrownBy(() -> new ArtifactUpload("../work.zip", null, InputStream.nullInputStream()));
        assertThatIllegalArgumentException().isThrownBy(() -> new ArtifactUpload("work\n.zip", null, InputStream.nullInputStream()));
        try (var server = new TestBusinessServer(); var client = analysis(server)) {
            assertThatIllegalArgumentException().isThrownBy(() -> client.reportsByAssignment(".."));
            assertThatIllegalArgumentException().isThrownBy(() -> client.analyze(
                    new AnalysisRequest(null, UUID.randomUUID(), META)));
            assertThat(server.calls()).isZero();
        }
    }

    static GatewayHttpTransport transport(TestBusinessServer server, RemoteService service, long jsonLimit) {
        return new GatewayHttpTransport(service, endpoint(server, 2000, 2000, 5000), jsonLimit, MAPPER);
    }

    static ServiceClientProperties.Endpoint endpoint(TestBusinessServer server, long read, long write, long call) {
        return new ServiceClientProperties.Endpoint(server.baseUrl(), Duration.ofSeconds(1),
                Duration.ofMillis(read), Duration.ofMillis(write), Duration.ofMillis(call));
    }

    static HttpStoreClient store(TestBusinessServer server, long upload, long download) {
        return new HttpStoreClient(transport(server, RemoteService.STORE, 1024 * 1024), upload, download);
    }

    static HttpAnalysisClient analysis(TestBusinessServer server) {
        return new HttpAnalysisClient(transport(server, RemoteService.ANALYSIS, 1024 * 1024));
    }

    static byte[] error(ErrorCode code) {
        return MAPPER.writeValueAsBytes(new ApiError(code, "LEAK-private-backend-details", TIME,
                "/internal/test", null, List.of()));
    }

    static byte[] bytes(InputStream input) {
        try {
            return input.readAllBytes();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    static void assertRemote(
            ThrowingCallable operation,
            RemoteService service, ErrorCode code, boolean unknown
    ) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(RemoteServiceException.class, exception -> {
            assertThat(exception.getService()).isEqualTo(service);
            assertThat(exception.getCode()).isEqualTo(code);
            assertThat(exception.isOutcomeUnknown()).isEqualTo(unknown);
            assertThat(exception.getMessage()).doesNotContain("LEAK-private");
        });
    }

    private static BuildReportResponse report(UUID id, UUID submission, UUID artifact, SubmissionMetadata metadata) {
        return new BuildReportResponse(id, submission, artifact, metadata, TIME, BuildStatus.PASSED,
                List.of(new CheckResult("ZIP_VALID", CheckStatus.PASSED, "Архив читается")));
    }
}
