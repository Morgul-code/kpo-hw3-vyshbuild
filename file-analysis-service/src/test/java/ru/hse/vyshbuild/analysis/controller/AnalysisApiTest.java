package ru.hse.vyshbuild.analysis.controller;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.hse.vyshbuild.analysis.repository.BuildReportRepository;
import ru.hse.vyshbuild.analysis.support.TestStoreServer;
import ru.hse.vyshbuild.contracts.ApiPaths;
import ru.hse.vyshbuild.contracts.analysis.AnalysisRequest;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.contracts.report.BuildReportResponse;
import ru.hse.vyshbuild.contracts.report.BuildStatus;
import ru.hse.vyshbuild.contracts.report.CheckStatus;
import ru.hse.vyshbuild.contracts.submission.SubmissionMetadata;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.datasource.url=jdbc:h2:mem:analysis-api-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
                "clients.store.connect-timeout=500ms",
                "clients.store.read-timeout=2s",
                "clients.store.download-timeout=4s",
                "analysis.max-concurrent=2"
        }
)
@ActiveProfiles("test")
class AnalysisApiTest {
    private static final TestStoreServer STORE = startStore();

    @TempDir
    private static Path directory;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("clients.store.base-url", STORE::baseUrl);
        registry.add("archive.temp-directory", () -> directory.resolve("spool").toString());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper mapper;

    @Autowired
    private BuildReportRepository repository;

    private final HttpClient client = HttpClient.newHttpClient();
    private byte[] project;

    @BeforeEach
    void setUp() throws IOException {
        STORE.reset();
        project = zip(Map.of("pom.xml", "<project/>", "src/main/java/example/Library.java", "class Library {}"));
        STORE.binary(project);
    }

    @AfterEach
    void cleanUp() throws IOException {
        client.close();
        repository.deleteAll();
        var spool = directory.resolve("spool");
        if (Files.exists(spool)) {
            try (var files = Files.list(spool)) {
                assertThat(files.toList()).isEmpty();
            }
        }
    }

    @AfterAll
    static void stopStore() {
        STORE.close();
    }

    @Test
    @DisplayName("HTTP: анализ получает файл из Store, возвращает 201 и выдаёт сохранённый отчёт всеми GET API")
    void analyzesAndReadsReports() throws Exception {
        var request = request();
        var response = post(request);

        assertThat(response.statusCode()).isEqualTo(201);
        var report = report(response);
        assertThat(report.submissionId()).isEqualTo(request.submissionId());
        assertThat(report.artifactId()).isEqualTo(request.artifactId());
        assertThat(report.metadata()).isEqualTo(request.metadata());
        assertThat(report.status()).isEqualTo(BuildStatus.PASSED);
        assertThat(report.checks()).hasSize(5);
        assertThat(STORE.lastPath()).isEqualTo("/internal/artifacts/" + request.artifactId() + "/content");
        var location = "/internal/reports/" + report.reportId();
        assertThat(response.headers().firstValue("Location")).contains(location);
        assertThat(report(get(location))).isEqualTo(report);
        assertThat(report(get("/internal/submissions/" + request.submissionId() + "/report"))).isEqualTo(report);
        var list = get("/internal/assignments/hw-3/reports");
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(list.body()).size()).isEqualTo(1);
        assertThat(get("/internal/assignments/unknown/reports").body()).isEqualTo("[]".getBytes(StandardCharsets.UTF_8));
        assertThat(STORE.calls()).isEqualTo(1);
    }

    @Test
    @DisplayName("HTTP: повтор возвращает 200 и тот же отчёт даже при недоступном Store")
    void reusesReportWithoutDownloadingAgain() throws Exception {
        var request = request();
        var original = report(post(request));
        STORE.use(exchange -> TestStoreServer.respond(exchange, 503, "application/json", "LEAK-private".getBytes()));

        var repeated = post(request);

        assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(report(repeated)).isEqualTo(original);
        assertThat(repository.count()).isEqualTo(1);
        assertThat(STORE.calls()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"artifact", "student", "assignment"})
    @DisplayName("HTTP: тот же submissionId нельзя переиспользовать с другими входными данными")
    void rejectsChangedInput(String field) throws Exception {
        var original = request();
        var saved = report(post(original));
        var changed = new AnalysisRequest(original.submissionId(),
                field.equals("artifact") ? UUID.randomUUID() : original.artifactId(),
                new SubmissionMetadata(field.equals("student") ? "other-student" : original.metadata().studentId(),
                        field.equals("assignment") ? "other-assignment" : original.metadata().assignmentId()));

        assertError(post(changed), ErrorCode.CONFLICT);
        assertThat(repository.count()).isEqualTo(1);
        assertThat(report(get("/internal/reports/" + saved.reportId()))).isEqualTo(saved);
        assertThat(STORE.calls()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("HTTP: параллельные повторы создают один отчёт; конфликтующие данные не заменяют победителя")
    void handlesConcurrentRequests(boolean conflict) throws Exception {
        var arrived = new CountDownLatch(2);
        STORE.use(exchange -> {
            arrived.countDown();
            await(arrived);
            TestStoreServer.respond(exchange, 200, "application/octet-stream", project);
        });
        var first = request();
        var second = conflict
                ? new AnalysisRequest(first.submissionId(), UUID.randomUUID(), first.metadata()) : first;

        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> post(first));
            var two = executor.submit(() -> post(second));
            var responses = List.of(one.get(8, TimeUnit.SECONDS), two.get(8, TimeUnit.SECONDS));

            assertThat(responses).extracting(HttpResponse::statusCode)
                    .containsExactlyInAnyOrder(201, conflict ? 409 : 200);
            var created = responses.stream().filter(response -> response.statusCode() == 201).findFirst().orElseThrow();
            var saved = report(created);
            if (conflict) {
                assertError(responses.stream().filter(response -> response.statusCode() == 409).findFirst().orElseThrow(),
                        ErrorCode.CONFLICT);
            } else {
                assertThat(report(responses.getFirst()).reportId()).isEqualTo(report(responses.getLast()).reportId());
            }
            assertThat(repository.count()).isEqualTo(1);
            assertThat(report(get("/internal/submissions/" + first.submissionId() + "/report"))).isEqualTo(saved);
        }
    }

    @Test
    @DisplayName("HTTP: занятый анализатор отвечает 503 с Retry-After, но продолжает выдавать готовые отчёты")
    void boundsConcurrentWorkAndKeepsCachedReportsAvailable() throws Exception {
        var cachedRequest = request();
        var cached = report(post(cachedRequest));
        var arrived = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        STORE.use(exchange -> {
            arrived.countDown();
            await(release);
            TestStoreServer.respond(exchange, 200, "application/octet-stream", project);
        });
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> post(request()));
            var two = executor.submit(() -> post(request()));
            try {
                assertThat(arrived.await(5, TimeUnit.SECONDS)).isTrue();
                var busy = post(request());
                assertError(busy, ErrorCode.SERVICE_BUSY);
                assertThat(busy.headers().firstValue("Retry-After")).contains("1");
                var repeated = post(cachedRequest);
                assertThat(repeated.statusCode()).isEqualTo(200);
                assertThat(report(repeated)).isEqualTo(cached);
                assertThat(STORE.calls()).isEqualTo(3);
            } finally {
                release.countDown();
            }
            assertThat(one.get(8, TimeUnit.SECONDS).statusCode()).isEqualTo(201);
            assertThat(two.get(8, TimeUnit.SECONDS).statusCode()).isEqualTo(201);
        }
        assertThat(repository.count()).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("HTTP: повреждённый ZIP и непригодная структура — успешная обработка с FAILED-отчётом")
    void recordsNegativeChecks(boolean invalidZip) throws Exception {
        STORE.binary(invalidZip ? new byte[]{1, 2, 3} : zip(Map.of("README.md", "nothing else")));

        var response = post(request());

        assertThat(response.statusCode()).isEqualTo(201);
        var result = report(response);
        assertThat(result.status()).isEqualTo(BuildStatus.FAILED);
        assertThat(result.successful()).isFalse();
        assertThat(result.checks()).anySatisfy(check -> assertThat(check.status()).isEqualTo(CheckStatus.FAILED));
        assertThat(repository.count()).isEqualTo(1);
    }

    @ParameterizedTest
    @MethodSource("storeStatuses")
    @DisplayName("HTTP: ошибка Store даёт понятный статус и не сохраняет ложный отрицательный отчёт")
    void mapsStoreFailures(int status, ErrorCode code) throws Exception {
        STORE.use(exchange -> TestStoreServer.respond(exchange, status, "application/json", "LEAK-private".getBytes()));

        var response = post(request());

        assertError(response, code);
        assertThat(new String(response.body(), StandardCharsets.UTF_8)).doesNotContain("LEAK-private");
        assertThat(repository.count()).isZero();
    }

    static Stream<Arguments> storeStatuses() {
        return Stream.of(
                Arguments.of(404, ErrorCode.NOT_FOUND),
                Arguments.of(503, ErrorCode.DEPENDENCY_UNAVAILABLE),
                Arguments.of(504, ErrorCode.DEPENDENCY_TIMEOUT),
                Arguments.of(302, ErrorCode.DEPENDENCY_BAD_RESPONSE),
                Arguments.of(200, ErrorCode.DEPENDENCY_BAD_RESPONSE)
        );
    }

    @Test
    @DisplayName("HTTP: тайм-аут реального Store-соединения возвращает 504")
    void mapsNetworkReadTimeout() throws Exception {
        STORE.use(exchange -> {
            TestStoreServer.pause(2500);
            TestStoreServer.respond(exchange, 200, "application/octet-stream", project);
        });

        assertError(post(request()), ErrorCode.DEPENDENCY_TIMEOUT);
        assertThat(repository.count()).isZero();
        STORE.binary(project);
        assertThat(post(request()).statusCode()).isEqualTo(201);
    }

    @Test
    @DisplayName("HTTP: обрыв передачи артефакта не превращается в FAILED-проверку ZIP")
    void mapsInterruptedBodyTransfer() throws Exception {
        STORE.use(exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            exchange.sendResponseHeaders(200, project.length + 20);
            exchange.getResponseBody().write(project);
        });

        assertError(post(request()), ErrorCode.DEPENDENCY_UNAVAILABLE);
        assertThat(repository.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"submissionId\":\"not-a-uuid\"}", "not-json"})
    @DisplayName("HTTP: неверный JSON и обязательные поля проверяются до обращения к Store")
    void rejectsInvalidJson(String body) throws Exception {
        assertError(send(builder(ApiPaths.ANALYSES).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build()), ErrorCode.INVALID_REQUEST);
        assertThat(STORE.calls()).isZero();
        assertThat(repository.count()).isZero();
    }

    @Test
    @DisplayName("HTTP: вложенная валидация указывает поле metadata.studentId")
    void validatesNestedMetadata() throws Exception {
        var invalid = new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), new SubmissionMetadata(" ", "hw-3"));

        var error = assertError(post(invalid), ErrorCode.INVALID_REQUEST);

        assertThat(error.violations()).anySatisfy(violation ->
                assertThat(violation.field()).isEqualTo("metadata.studentId"));
        assertThat(STORE.calls()).isZero();
    }

    @Test
    @DisplayName("HTTP: отчёты разделены по заданиям; неизвестные отчёты и неверные UUID обрабатываются единообразно")
    void handlesQueriesAndNotFound() throws Exception {
        post(request());
        post(new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), new SubmissionMetadata("student-1", "hw-2")));
        assertThat(mapper.readTree(get("/internal/assignments/hw-3/reports").body()).size()).isEqualTo(1);
        assertError(get("/internal/reports/" + UUID.randomUUID()), ErrorCode.NOT_FOUND);
        assertError(get("/internal/submissions/" + UUID.randomUUID() + "/report"), ErrorCode.NOT_FOUND);
        assertError(get("/internal/reports/not-a-uuid"), ErrorCode.INVALID_REQUEST);
        assertError(get("/internal/assignments/" + "a".repeat(129) + "/reports"), ErrorCode.INVALID_REQUEST);
        assertError(get("/internal/unknown"), ErrorCode.NOT_FOUND);
    }

    @Test
    @DisplayName("HTTP: неверные метод, Content-Type и Accept сохраняют корректные HTTP-статусы")
    void handlesProtocolErrors() throws Exception {
        var method = send(builder(ApiPaths.ANALYSES).PUT(HttpRequest.BodyPublishers.noBody()).build());
        assertError(method, ErrorCode.METHOD_NOT_ALLOWED);
        assertThat(method.headers().firstValue("Allow").orElseThrow()).contains("POST");
        assertError(send(builder(ApiPaths.ANALYSES).header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build()), ErrorCode.UNSUPPORTED_MEDIA_TYPE);
        assertError(send(builder("/internal/reports/" + UUID.randomUUID()).header("Accept", "application/xml")
                .GET().build()), ErrorCode.NOT_ACCEPTABLE);
    }

    private static TestStoreServer startStore() {
        try {
            return new TestStoreServer();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private HttpResponse<byte[]> post(AnalysisRequest request) throws Exception {
        return send(builder(ApiPaths.ANALYSES).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(request))).build());
    }

    private HttpResponse<byte[]> get(String path) throws Exception {
        return send(builder(path).GET().build());
    }

    private HttpRequest.Builder builder(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(8));
    }

    private HttpResponse<byte[]> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private BuildReportResponse report(HttpResponse<byte[]> response) {
        return mapper.readValue(response.body(), BuildReportResponse.class);
    }

    private ApiError assertError(HttpResponse<byte[]> response, ErrorCode code) {
        assertThat(response.statusCode()).isEqualTo(code.httpStatus());
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/json");
        var error = mapper.readValue(response.body(), ApiError.class);
        assertThat(error.code()).isEqualTo(code);
        assertThat(error.status()).isEqualTo(response.statusCode());
        assertThat(error.message()).isNotBlank();
        assertThat(error.timestamp()).isNotNull();
        assertThat(error.path()).startsWith("/internal/");
        return error;
    }

    private static AnalysisRequest request() {
        return new AnalysisRequest(UUID.randomUUID(), UUID.randomUUID(), new SubmissionMetadata("student-1", "hw-3"));
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IOException("Test barrier timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException(exception);
        }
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
