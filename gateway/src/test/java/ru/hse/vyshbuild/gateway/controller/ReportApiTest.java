package ru.hse.vyshbuild.gateway.controller;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.util.UriUtils;
import ru.hse.vyshbuild.contracts.ApiPaths;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.AssignmentReportsResponse;
import ru.hse.vyshbuild.contracts.report.AssignmentSummaryResponse;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckResult;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import ru.hse.vyshbuild.contracts.submission.SubmissionStatus;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.RemoteService;
import ru.hse.vyshbuild.gateway.client.RemoteServiceException;
import ru.hse.vyshbuild.gateway.client.StoreClient;
import ru.hse.vyshbuild.gateway.repository.SubmissionRepository;
import ru.hse.vyshbuild.gateway.service.SubmissionRegistry;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:report-api-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE"
)
@ActiveProfiles("test")
class ReportApiTest {
    private static final String ASSIGNMENT = "ДЗ-3";
    @LocalServerPort
    private int port;
    @Autowired
    private SubmissionRegistry registry;
    @Autowired
    private SubmissionRepository repository;
    @Autowired
    private JsonMapper mapper;
    @MockitoBean
    private AnalysisClient analysis;
    @MockitoBean
    private StoreClient store;
    private final HttpClient client = HttpClient.newHttpClient();
    private final List<BuildReportResponse> savedReports = new ArrayList<>();

    @BeforeEach
    void configureReadClient() {
        when(analysis.reportsByAssignment(anyString())).thenAnswer(invocation -> savedReports.stream()
                .filter(report -> report.metadata().assignmentId().equals(invocation.getArgument(0))).toList());
        when(analysis.report(any())).thenAnswer(invocation -> savedReports.stream()
                .filter(report -> report.reportId().equals(invocation.getArgument(0))).findFirst().orElseThrow());
    }

    @AfterEach
    void cleanUp() {
        try {
            verifyNoInteractions(store);
            verify(analysis, never()).analyze(any());
        } finally {
            client.close();
            repository.deleteAll();
        }
    }

    @ParameterizedTest
    @EnumSource(BuildStatus.class)
    void returnsBuildReportWithComputedSuccessfulFlag(BuildStatus status) throws Exception {
        var id = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, status);
        var expected = savedReports.getFirst();

        var response = get(reportPath(id));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(mapper.readValue(response.body(), BuildReportResponse.class)).isEqualTo(expected);
        assertThat(mapper.readTree(response.body()).get("successful").booleanValue()).isEqualTo(status == BuildStatus.PASSED);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/json");
        assertThat(registry.get(id).status()).isEqualTo(SubmissionStatus.COMPLETED);
    }

    @ParameterizedTest
    @EnumSource(value = SubmissionStatus.class, names = {"RECEIVED", "STORED", "ANALYZING", "ERROR"})
    void returnsStateConflictInsteadOfStartingAnalysis(SubmissionStatus status) throws Exception {
        var id = seed(ASSIGNMENT, status, BuildStatus.PASSED);
        var error = assertError(get(reportPath(id)), ErrorCode.CONFLICT);
        assertThat(error.submissionId()).isEqualTo(id);
        assertThat(error.violations()).anySatisfy(violation -> assertThat(violation.message()).contains("ещё не завершена"));
        assertThat(registry.get(id).status()).isEqualTo(status);
        verifyNoInteractions(analysis);
    }

    @Test
    @DisplayName("HTTP: выдача и сводка учитывают все попытки, ожидание и технические ошибки")
    void returnsAssignmentReportsAndConsistentSummary() throws Exception {
        seed(ASSIGNMENT, SubmissionStatus.RECEIVED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.STORED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.ANALYZING, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.ERROR, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.FAILED);
        seed("ДЗ-2", SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        var versions = repository.findAll().stream().map(entity -> entity.getId() + ":" + entity.getVersion()).sorted().toList();

        var response = get(assignmentPath(ASSIGNMENT, "reports"));
        var summaryResponse = get(assignmentPath(ASSIGNMENT, "summary"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(summaryResponse.statusCode()).isEqualTo(200);
        var reports = mapper.readValue(response.body(), AssignmentReportsResponse.class);
        assertThat(reports.assignmentId()).isEqualTo(ASSIGNMENT);
        assertThat(reports.submissions()).hasSize(7).allSatisfy(result -> {
            assertThat(result.submission().metadata().assignmentId()).isEqualTo(ASSIGNMENT);
            if (result.submission().status() == SubmissionStatus.COMPLETED) {
                assertThat(result.report().reportId()).isEqualTo(result.submission().reportId());
            } else {
                assertThat(result.report()).isNull();
            }
        });
        assertThat(reports.submissions()).extracting(result -> result.submission().submissionId()).containsExactlyElementsOf(
                registry.listByAssignment(ASSIGNMENT).stream().map(submission -> submission.submissionId()).toList());
        assertThat(mapper.readValue(summaryResponse.body(), AssignmentSummaryResponse.class))
                .isEqualTo(new AssignmentSummaryResponse(ASSIGNMENT, 7, 3, 3, 1, 2, 1));
        assertThat(repository.findAll().stream().map(entity -> entity.getId() + ":" + entity.getVersion()).sorted().toList())
                .isEqualTo(versions);
        verify(analysis, times(2)).reportsByAssignment(ASSIGNMENT);
        verify(analysis, never()).report(any());
        verify(analysis, never()).findBySubmission(any());
    }

    @Test
    void unknownAssignmentReturnsEmptyListsAndZeroSummary() throws Exception {
        var reports = get(assignmentPath("unknown", "reports"));
        var summary = get(assignmentPath("unknown", "summary"));
        assertThat(reports.statusCode()).isEqualTo(200);
        assertThat(summary.statusCode()).isEqualTo(200);
        assertThat(mapper.readValue(reports.body(), AssignmentReportsResponse.class).submissions()).isEmpty();
        assertThat(mapper.readValue(summary.body(), AssignmentSummaryResponse.class))
                .isEqualTo(new AssignmentSummaryResponse("unknown", 0, 0, 0, 0, 0, 0));
        verifyNoInteractions(analysis);
    }

    @Test
    void unfinishedAssignmentIsAvailableWithoutAnalyze() throws Exception {
        seed(ASSIGNMENT, SubmissionStatus.RECEIVED, BuildStatus.PASSED);
        seed(ASSIGNMENT, SubmissionStatus.ERROR, BuildStatus.PASSED);
        assertThat(get(assignmentPath(ASSIGNMENT, "reports")).statusCode()).isEqualTo(200);
        var response = get(assignmentPath(ASSIGNMENT, "summary"));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(mapper.readValue(response.body(), AssignmentSummaryResponse.class))
                .isEqualTo(new AssignmentSummaryResponse(ASSIGNMENT, 2, 1, 0, 1, 0, 0));
        verifyNoInteractions(analysis);
    }

    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, names = {
            "DEPENDENCY_UNAVAILABLE", "DEPENDENCY_TIMEOUT", "DEPENDENCY_BAD_RESPONSE", "SERVICE_BUSY", "NOT_FOUND"
    })
    void returnsStructuredErrorsWithoutChangingCompletedState(ErrorCode remoteCode) throws Exception {
        var id = seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        doThrow(remote(remoteCode)).when(analysis).report(any());
        doThrow(remote(remoteCode)).when(analysis).reportsByAssignment(anyString());
        var expected = remoteCode == ErrorCode.NOT_FOUND ? ErrorCode.DEPENDENCY_BAD_RESPONSE : remoteCode;

        var singleError = assertError(get(reportPath(id)), expected);
        var reportsError = assertError(get(assignmentPath(ASSIGNMENT, "reports")), expected);
        var summaryResponse = get(assignmentPath(ASSIGNMENT, "summary"));
        assertError(summaryResponse, expected);

        assertThat(singleError.submissionId()).isEqualTo(id);
        assertThat(reportsError.submissionId()).isNull();
        if (remoteCode == ErrorCode.SERVICE_BUSY) {
            assertThat(summaryResponse.headers().firstValue("Retry-After")).contains("1");
        }
        assertThat(registry.get(id).status()).isEqualTo(SubmissionStatus.COMPLETED);
    }

    @Test
    void missingReportDoesNotBecomeAnEmptySuccessfulResponse() throws Exception {
        seed(ASSIGNMENT, SubmissionStatus.COMPLETED, BuildStatus.PASSED);
        doReturn(List.of()).when(analysis).reportsByAssignment(ASSIGNMENT);
        assertError(get(assignmentPath(ASSIGNMENT, "reports")), ErrorCode.DEPENDENCY_BAD_RESPONSE);
        assertError(get(assignmentPath(ASSIGNMENT, "summary")), ErrorCode.DEPENDENCY_BAD_RESPONSE);
    }

    @Test
    void returnsNotFoundAndValidationErrorsForSubmissionIds() throws Exception {
        assertError(get(reportPath(UUID.randomUUID())), ErrorCode.NOT_FOUND);
        var error = assertError(get(ApiPaths.SUBMISSIONS + "/bad-id/report"), ErrorCode.INVALID_REQUEST);
        assertThat(error.violations()).anySatisfy(violation -> assertThat(violation.field()).isEqualTo("submissionId"));
        verifyNoInteractions(analysis);
    }

    @Test
    void validatesAssignmentIdentifiersAtHttpBoundary() throws Exception {
        for (var assignment : List.of(" ", "a".repeat(129))) {
            for (var resource : List.of("reports", "summary")) {
                var error = assertError(get(assignmentPath(assignment, resource)), ErrorCode.INVALID_REQUEST);
                assertThat(error.violations()).anySatisfy(violation -> assertThat(violation.field()).isEqualTo("assignmentId"));
            }
        }
        verifyNoInteractions(analysis);
    }

    @Test
    void preservesMethodAndFormatErrorsForNewEndpoints() throws Exception {
        for (var path : List.of(reportPath(UUID.randomUUID()), assignmentPath(ASSIGNMENT, "reports"),
                assignmentPath(ASSIGNMENT, "summary"))) {
            var methodError = send(request(path).POST(HttpRequest.BodyPublishers.noBody()).build());
            assertError(methodError, ErrorCode.METHOD_NOT_ALLOWED);
            assertThat(methodError.headers().firstValue("Allow").orElseThrow()).contains("GET");
            var formatError = send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(10)).header("Accept", "text/plain").GET().build());
            assertError(formatError, ErrorCode.NOT_ACCEPTABLE);
        }
        verifyNoInteractions(analysis);
    }

    private UUID seed(String assignment, SubmissionStatus status, BuildStatus buildStatus) {
        var received = registry.register(new SubmissionMetadata("same-student", assignment));
        var id = received.submissionId();
        if (status == SubmissionStatus.RECEIVED) {
            return id;
        }
        registry.markStored(id, UUID.randomUUID());
        var stored = registry.get(id);
        var report = new BuildReportResponse(UUID.randomUUID(), id, stored.artifactId(), stored.metadata(), Instant.now(),
                buildStatus, List.of(new CheckResult("ZIP_VALID",
                buildStatus == BuildStatus.PASSED ? CheckStatus.PASSED : CheckStatus.FAILED, "ZIP")));
        if (status != SubmissionStatus.STORED) {
            registry.startAnalysis(id);
        }
        if (status == SubmissionStatus.COMPLETED) {
            registry.complete(id, report.reportId());
            savedReports.add(report);
        } else if (status == SubmissionStatus.ERROR) {
            registry.fail(id);
            savedReports.add(report); // GET не должен восстанавливать такой сохранённый, но не закреплённый отчёт.
        }
        return id;
    }

    private static RemoteServiceException remote(ErrorCode code) {
        return new RemoteServiceException(RemoteService.ANALYSIS, code, false, new IllegalStateException("private diagnostic"));
    }

    private static String reportPath(UUID id) {
        return ApiPaths.SUBMISSIONS + "/" + id + "/report";
    }

    private static String assignmentPath(String assignment, String resource) {
        return "/api/assignments/" + UriUtils.encodePathSegment(assignment, StandardCharsets.UTF_8) + "/" + resource;
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).header("Accept", "application/json");
    }

    private HttpResponse<byte[]> get(String path) throws Exception {
        return send(request(path).GET().build());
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
        assertThat(error.message()).isNotBlank().doesNotContain("private diagnostic");
        assertThat(mapper.readTree(response.body()).get("status").intValue()).isEqualTo(code.httpStatus());
        return error;
    }
}
