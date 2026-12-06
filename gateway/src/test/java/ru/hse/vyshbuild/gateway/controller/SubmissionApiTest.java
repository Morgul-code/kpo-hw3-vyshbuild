package ru.hse.vyshbuild.gateway.controller;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ContentDisposition;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ru.hse.vyshbuild.contracts.ApiPaths;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionResponse;
import ru.hse.vyshbuild.contracts.submission.SubmissionResult;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.ArtifactUpload;
import ru.hse.vyshbuild.gateway.client.RemoteService;
import ru.hse.vyshbuild.gateway.client.RemoteServiceException;
import ru.hse.vyshbuild.gateway.client.StoreClient;
import ru.hse.vyshbuild.gateway.repository.SubmissionRepository;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:submission-api-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
                "clients.max-upload-size=4KB"
        }
)
@ActiveProfiles("test")
class SubmissionApiTest {
    private static final SubmissionMetadata METADATA = new SubmissionMetadata("студент-1", "ДЗ-3");
    private static final String BOUNDARY = "submission-api-test-boundary";

    @LocalServerPort
    private int port;
    @Autowired
    private JsonMapper mapper;
    @Autowired
    private SubmissionRepository repository;
    @MockitoBean
    private StoreClient store;
    @MockitoBean
    private AnalysisClient analysis;

    private final HttpClient client = HttpClient.newHttpClient();
    private BuildStatus buildStatus = BuildStatus.PASSED;
    private byte[] forwardedBytes;
    private String forwardedFilename;

    @BeforeEach
    void configureClients() {
        when(store.upload(any())).thenAnswer(invocation -> {
            ArtifactUpload upload = invocation.getArgument(0);
            forwardedBytes = upload.content().readAllBytes();
            forwardedFilename = upload.filename();
            return new ArtifactResponse(UUID.randomUUID(), upload.filename(), upload.contentType(),
                    forwardedBytes.length, Instant.now());
        });
        when(analysis.analyze(any())).thenAnswer(invocation -> {
            AnalysisRequest request = invocation.getArgument(0);
            return new BuildReportResponse(UUID.randomUUID(), request.submissionId(), request.artifactId(),
                    request.metadata(), Instant.now(), buildStatus, List.of(new CheckResult("ZIP_VALID",
                    buildStatus == BuildStatus.PASSED ? CheckStatus.PASSED : CheckStatus.FAILED, "Результат проверки")));
        });
    }

    @AfterEach
    void cleanUp() {
        client.close();
        repository.deleteAll();
    }

    @ParameterizedTest
    @EnumSource(BuildStatus.class)
    @DisplayName("HTTP: синхронная сдача возвращает 201, Location, идентификаторы и отчёт")
    void submitsAndReadsSubmission(BuildStatus status) throws Exception {
        buildStatus = status;
        var content = new byte[]{0, 1, 2, 13, 10, -1};
        var response = upload(METADATA, "работа \"финал\".ZIP", content);

        assertThat(response.statusCode()).isEqualTo(201);
        var result = mapper.readValue(response.body(), SubmissionResult.class);
        assertThat(result.submission().submissionId()).isNotNull();
        assertThat(result.submission().metadata()).isEqualTo(METADATA);
        assertThat(result.submission().status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(result.submission().submittedAt()).isNotNull();
        assertThat(result.submission().artifactId()).isEqualTo(result.report().artifactId());
        assertThat(result.submission().reportId()).isEqualTo(result.report().reportId());
        assertThat(result.report().submissionId()).isEqualTo(result.submission().submissionId());
        assertThat(result.report().metadata()).isEqualTo(METADATA);
        assertThat(result.report().status()).isEqualTo(status);
        assertThat(mapper.readTree(response.body()).get("report").get("successful").booleanValue())
                .isEqualTo(status == BuildStatus.PASSED);
        assertThat(forwardedBytes).isEqualTo(content);
        assertThat(forwardedFilename).isEqualTo("работа \"финал\".ZIP");
        var location = ApiPaths.SUBMISSIONS + "/" + result.submission().submissionId();
        assertThat(response.headers().firstValue("Location")).contains(location);
        var saved = get(location);
        assertThat(saved.statusCode()).isEqualTo(200);
        var persisted = mapper.readValue(saved.body(), SubmissionResponse.class);
        assertThat(persisted.submissionId()).isEqualTo(result.submission().submissionId());
        assertThat(persisted.status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(persisted.reportId()).isEqualTo(result.report().reportId());
        assertThat(repository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("HTTP: повторная сдача создаёт новую попытку с отдельными идентификаторами")
    void createsIndependentAttempts() throws Exception {
        var first = mapper.readValue(upload(METADATA, "work.zip", new byte[]{1}).body(), SubmissionResult.class);
        var second = mapper.readValue(upload(METADATA, "work.zip", new byte[]{2}).body(), SubmissionResult.class);
        assertThat(first.submission().submissionId()).isNotEqualTo(second.submission().submissionId());
        assertThat(first.submission().artifactId()).isNotEqualTo(second.submission().artifactId());
        assertThat(first.submission().reportId()).isNotEqualTo(second.submission().reportId());
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("HTTP: пустой ZIP передаётся Analyze и может дать красный завершённый отчёт")
    void passesEmptyArchiveToAnalysis() throws Exception {
        buildStatus = BuildStatus.FAILED;
        var response = upload(METADATA, "empty.zip", new byte[0]);
        assertThat(response.statusCode()).isEqualTo(201);
        var result = mapper.readValue(response.body(), SubmissionResult.class);
        assertThat(result.submission().status()).isEqualTo(SubmissionStatus.COMPLETED);
        assertThat(result.report().successful()).isFalse();
        assertThat(forwardedBytes).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"store", "analysis"})
    @DisplayName("HTTP: недоступный сервис возвращает 503 с submissionId и читаемым ERROR")
    void returnsPartialFailure(String dependency) throws Exception {
        var remote = new RemoteServiceException(dependency.equals("store") ? RemoteService.STORE : RemoteService.ANALYSIS,
                ErrorCode.DEPENDENCY_UNAVAILABLE, true, new IllegalStateException("private diagnostic"));
        if (dependency.equals("store")) {
            doThrow(remote).when(store).upload(any());
        } else {
            doThrow(remote).when(analysis).analyze(any());
        }
        var error = assertError(upload(METADATA, "work.zip", new byte[]{1}), ErrorCode.DEPENDENCY_UNAVAILABLE);
        assertThat(error.submissionId()).isNotNull();
        assertThat(error.message()).doesNotContain("private diagnostic");
        var saved = get(ApiPaths.SUBMISSIONS + "/" + error.submissionId());
        assertThat(saved.statusCode()).isEqualTo(200);
        var submission = mapper.readValue(saved.body(), SubmissionResponse.class);
        assertThat(submission.status()).isEqualTo(SubmissionStatus.ERROR);
        assertThat(submission.reportId()).isNull();
        if (dependency.equals("store")) {
            assertThat(submission.artifactId()).isNull();
        } else {
            assertThat(submission.artifactId()).isNotNull();
        }
    }

    @Test
    void acceptsExactFileSizeLimit() throws Exception {
        assertThat(upload(METADATA, "work.zip", new byte[4096]).statusCode()).isEqualTo(201);
        assertThat(forwardedBytes).hasSize(4096);
    }

    @Test
    void rejectsOversizeFileBeforeRegistration() throws Exception {
        assertError(upload(METADATA, "work.zip", new byte[4097]), ErrorCode.PAYLOAD_TOO_LARGE);
        assertNothingSubmitted();
    }

    @Test
    void rejectsOversizeRequestBeforeRegistration() throws Exception {
        var body = new ByteArrayOutputStream();
        part(body, "extra", null, null, new byte[1024 * 1024 + 4097]);
        finish(body);
        assertError(multipart(body.toByteArray()), ErrorCode.PAYLOAD_TOO_LARGE);
        assertNothingSubmitted();
    }

    @ParameterizedTest
    @ValueSource(strings = {"file", "metadata"})
    void requiresBothParts(String missing) throws Exception {
        var body = new ByteArrayOutputStream();
        if (!missing.equals("metadata")) {
            part(body, "metadata", null, "application/json", mapper.writeValueAsBytes(METADATA));
        }
        if (!missing.equals("file")) {
            part(body, "file", "work.zip", "application/zip", new byte[]{1});
        }
        finish(body);
        var error = assertError(multipart(body.toByteArray()), ErrorCode.INVALID_REQUEST);
        assertThat(error.violations()).anySatisfy(violation -> assertThat(violation.field()).isEqualTo(missing));
        assertNothingSubmitted();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"studentId\":\" \",\"assignmentId\":\"hw-3\"}", "not-json", "null"})
    void rejectsInvalidMetadataJson(String metadata) throws Exception {
        var body = new ByteArrayOutputStream();
        part(body, "metadata", null, "application/json", metadata.getBytes(StandardCharsets.UTF_8));
        part(body, "file", "work.zip", "application/zip", new byte[]{1});
        finish(body);
        assertError(multipart(body.toByteArray()), ErrorCode.INVALID_REQUEST);
        assertNothingSubmitted();
    }

    @ParameterizedTest
    @ValueSource(strings = {"../work.zip", "folder/work.zip", "C:\\work.zip", ".", "..", ""})
    void rejectsUnsafeFilename(String filename) throws Exception {
        assertError(upload(METADATA, filename, new byte[]{1}), ErrorCode.INVALID_REQUEST);
        assertNothingSubmitted();
    }

    @Test
    void rejectsUnsupportedExtension() throws Exception {
        assertError(upload(METADATA, "work.rar", new byte[]{1}), ErrorCode.UNSUPPORTED_FILE_TYPE);
        assertNothingSubmitted();
    }

    @ParameterizedTest
    @ValueSource(strings = {".", "..", "a/b", "a\\b", "a;b", "hw\n3"})
    void rejectsUnqueryableAssignment(String assignment) throws Exception {
        var error = assertError(upload(new SubmissionMetadata("student", assignment), "work.zip", new byte[]{1}),
                ErrorCode.INVALID_REQUEST);
        assertThat(error.violations()).anySatisfy(violation -> assertThat(violation.field()).isEqualTo("assignmentId"));
        assertNothingSubmitted();
    }

    @Test
    void rejectsWrongMetadataContentType() throws Exception {
        var body = new ByteArrayOutputStream();
        part(body, "metadata", null, "text/plain", mapper.writeValueAsBytes(METADATA));
        part(body, "file", "work.zip", "application/zip", new byte[]{1});
        finish(body);
        assertError(multipart(body.toByteArray()), ErrorCode.UNSUPPORTED_MEDIA_TYPE);
        assertNothingSubmitted();
    }

    @Test
    void rejectsMalformedMultipart() throws Exception {
        var response = send(request(ApiPaths.SUBMISSIONS).header("Content-Type", "multipart/form-data")
                .POST(HttpRequest.BodyPublishers.ofString("not-multipart")).build());
        assertError(response, ErrorCode.INVALID_REQUEST);
        assertNothingSubmitted();
    }

    @Test
    void rejectsNonMultipartRequest() throws Exception {
        assertError(send(request(ApiPaths.SUBMISSIONS).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build()), ErrorCode.UNSUPPORTED_MEDIA_TYPE);
        assertNothingSubmitted();
    }

    @Test
    void returnsStructuredLookupErrors() throws Exception {
        assertError(get(ApiPaths.SUBMISSIONS + "/" + UUID.randomUUID()), ErrorCode.NOT_FOUND);
        var error = assertError(get(ApiPaths.SUBMISSIONS + "/not-a-uuid"), ErrorCode.INVALID_REQUEST);
        assertThat(error.violations()).anySatisfy(violation -> assertThat(violation.field()).isEqualTo("submissionId"));
        assertError(get("/api/unknown"), ErrorCode.NOT_FOUND);
        assertNothingSubmitted();
    }

    @Test
    void preservesAllowHeaderForUnsupportedMethod() throws Exception {
        var response = send(request(ApiPaths.SUBMISSIONS + "/" + UUID.randomUUID()).DELETE().build());
        assertError(response, ErrorCode.METHOD_NOT_ALLOWED);
        assertThat(response.headers().firstValue("Allow").orElseThrow()).contains("GET");
        assertNothingSubmitted();
    }

    @Test
    void rejectsUnsupportedResponseFormat() throws Exception {
        var response = send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + ApiPaths.SUBMISSIONS))
                .header("Accept", "text/plain").GET().build());
        // Для коллекции нет GET: проверяем negotiation на существующем GET ресурсе.
        assertError(response, ErrorCode.METHOD_NOT_ALLOWED);
        var notAcceptable = send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + ApiPaths.SUBMISSIONS + "/" + UUID.randomUUID()))
                .header("Accept", "text/plain").GET().build());
        assertError(notAcceptable, ErrorCode.NOT_ACCEPTABLE);
        assertNothingSubmitted();
    }

    private HttpResponse<byte[]> upload(SubmissionMetadata metadata, String filename, byte[] bytes) throws Exception {
        var body = new ByteArrayOutputStream();
        part(body, "metadata", null, "application/json", mapper.writeValueAsBytes(metadata));
        part(body, "file", filename, "application/zip", bytes);
        finish(body);
        return multipart(body.toByteArray());
    }

    private void part(ByteArrayOutputStream body, String name, String filename, String type, byte[] bytes) throws Exception {
        var disposition = ContentDisposition.formData().name(name);
        if (filename != null) {
            disposition.filename(filename);
        }
        body.write(("--" + BOUNDARY + "\r\nContent-Disposition: " + disposition.build() + "\r\n"
                + (type == null ? "" : "Content-Type: " + type + "\r\n") + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(bytes);
        body.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private void finish(ByteArrayOutputStream body) throws Exception {
        body.write(("--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private HttpResponse<byte[]> multipart(byte[] bytes) throws Exception {
        return send(request(ApiPaths.SUBMISSIONS).header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build());
    }

    private HttpResponse<byte[]> get(String path) throws Exception {
        return send(request(path).GET().build());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).header("Accept", "application/json");
    }

    private HttpResponse<byte[]> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private ApiError assertError(HttpResponse<byte[]> response, ErrorCode code) {
        assertThat(response.statusCode()).isEqualTo(code.httpStatus());
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/json");
        var error = mapper.readValue(response.body(), ApiError.class);
        assertThat(error.code()).isEqualTo(code);
        assertThat(error.path()).startsWith("/api/");
        assertThat(error.timestamp()).isNotNull();
        assertThat(error.message()).isNotBlank();
        assertThat(mapper.readTree(response.body()).get("status").intValue()).isEqualTo(code.httpStatus());
        return error;
    }

    private void assertNothingSubmitted() {
        assertThat(repository.count()).isZero();
        verifyNoInteractions(store, analysis);
    }
}
