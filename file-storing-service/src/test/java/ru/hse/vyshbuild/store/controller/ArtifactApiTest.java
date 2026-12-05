package ru.hse.vyshbuild.store.controller;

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
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ContentDisposition;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.hse.vyshbuild.contracts.ApiPaths;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;
import ru.hse.vyshbuild.contracts.error.ApiError;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.store.repository.ArtifactRepository;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "storage.max-file-size=4KB"
)
@ActiveProfiles("test")
class ArtifactApiTest {
    @TempDir
    private static Path directory;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("storage.root", () -> directory.resolve("artifacts").toString());
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:artifact-api-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE");
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper mapper;

    @Autowired
    private ArtifactRepository repository;

    private final HttpClient client = HttpClient.newHttpClient();

    @AfterEach
    void cleanUp() throws IOException {
        client.close();
        repository.deleteAll();
        var root = directory.resolve("artifacts");
        if (Files.exists(root)) {
            try (var files = Files.list(root)) {
                for (var file : files.toList()) {
                    Files.delete(file);
                }
            }
        }
    }

    @Test
    @DisplayName("HTTP: загрузка возвращает 201 и Location, метаданные и скачанные байты совпадают")
    void uploadsReadsAndDownloadsArtifact() throws Exception {
        var content = new byte[]{0, 1, 2, 13, 10, -1};
        var uploaded = upload("работа (финал).zip", "application/zip", content);

        assertThat(uploaded.statusCode()).isEqualTo(201);
        var artifact = mapper.readValue(uploaded.body(), ArtifactResponse.class);
        assertThat(artifact.artifactId()).isNotNull();
        assertThat(artifact.originalFilename()).isEqualTo("работа (финал).zip");
        assertThat(artifact.contentType()).isEqualTo("application/zip");
        assertThat(artifact.size()).isEqualTo(content.length);
        assertThat(artifact.storedAt()).isNotNull();
        var path = ApiPaths.ARTIFACTS + "/" + artifact.artifactId();
        assertThat(uploaded.headers().firstValue("Location")).contains(path);

        var metadata = get(path);
        assertThat(metadata.statusCode()).isEqualTo(200);
        assertThat(mapper.readValue(metadata.body(), ArtifactResponse.class)).isEqualTo(artifact);
        var downloaded = get(path + "/content");
        assertThat(downloaded.statusCode()).isEqualTo(200);
        assertThat(downloaded.body()).isEqualTo(content);
        assertThat(downloaded.headers().firstValue("Content-Type")).contains("application/octet-stream");
        assertThat(downloaded.headers().firstValue("Content-Length")).contains(String.valueOf(content.length));
        assertThat(downloaded.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        var disposition = ContentDisposition.parse(downloaded.headers().firstValue("Content-Disposition").orElseThrow());
        assertThat(disposition.getType()).isEqualTo("attachment");
        assertThat(disposition.getFilename()).isEqualTo(artifact.originalFilename());
        assertThat(repository.count()).isEqualTo(1);
        assertOnlyArtifact(artifact.artifactId());
    }

    @Test
    @DisplayName("HTTP: одинаковые исходные имена создают разные артефакты и не перезаписывают файлы")
    void sameFilenameCreatesDifferentArtifacts() throws Exception {
        var first = mapper.readValue(upload("work.zip", "application/zip", new byte[]{1}).body(), ArtifactResponse.class);
        var second = mapper.readValue(upload("work.zip", "application/zip", new byte[]{2}).body(), ArtifactResponse.class);

        assertThat(first.artifactId()).isNotEqualTo(second.artifactId());
        assertThat(get(ApiPaths.ARTIFACTS + "/" + first.artifactId() + "/content").body()).containsExactly((byte) 1);
        assertThat(get(ApiPaths.ARTIFACTS + "/" + second.artifactId() + "/content").body()).containsExactly((byte) 2);
        assertThat(repository.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("HTTP: пустой файл сохраняется, решение о качестве содержимого принимает Analyze")
    void acceptsEmptyFile() throws Exception {
        var response = upload("empty.zip", "application/zip", new byte[0]);

        assertThat(response.statusCode()).isEqualTo(201);
        var artifact = mapper.readValue(response.body(), ArtifactResponse.class);
        assertThat(artifact.size()).isZero();
        var download = get(ApiPaths.ARTIFACTS + "/" + artifact.artifactId() + "/content");
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).isEmpty();
    }

    @Test
    @DisplayName("HTTP: отсутствующий тип заменяется на octet-stream, HTML скачивается как вложение")
    void handlesContentTypeSafely() throws Exception {
        var withoutType = upload("source.java", null, new byte[]{1});
        assertThat(withoutType.statusCode()).isEqualTo(201);
        assertThat(mapper.readValue(withoutType.body(), ArtifactResponse.class).contentType())
                .isEqualTo("application/octet-stream");

        var html = upload("page.html", "text/html", "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8));
        assertThat(html.statusCode()).isEqualTo(201);
        var artifact = mapper.readValue(html.body(), ArtifactResponse.class);
        var download = get(ApiPaths.ARTIFACTS + "/" + artifact.artifactId() + "/content");
        assertThat(download.headers().firstValue("Content-Type")).contains("application/octet-stream");
        assertThat(download.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment;");
    }

    @Test
    @DisplayName("HTTP: файл ровно на границе лимита принимается")
    void acceptsExactLimit() throws Exception {
        var response = upload("work.zip", "application/zip", new byte[4096]);

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(mapper.readValue(response.body(), ArtifactResponse.class).size()).isEqualTo(4096);
    }

    @Test
    @DisplayName("HTTP: реальный multipart-парсер отклоняет превышение лимита с JSON и статусом 413")
    void rejectsOversizeMultipart() throws Exception {
        assertError(upload("work.zip", "application/zip", new byte[4097]), ErrorCode.PAYLOAD_TOO_LARGE);
        assertNothingStored();
    }

    @Test
    @DisplayName("HTTP: общий лимит запроса защищает и от слишком больших дополнительных полей")
    void rejectsOversizeRequest() throws Exception {
        var body = new ByteArrayOutputStream();
        body.write("--large-request\r\nContent-Disposition: form-data; name=\"extra\"\r\n\r\n"
                .getBytes(StandardCharsets.UTF_8));
        body.write(new byte[1024 * 1024 + 4096]);
        body.write("\r\n--large-request--\r\n".getBytes(StandardCharsets.UTF_8));
        var response = send(request(ApiPaths.ARTIFACTS)
                .header("Content-Type", "multipart/form-data; boundary=large-request")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build());

        assertError(response, ErrorCode.PAYLOAD_TOO_LARGE);
        assertNothingStored();
    }

    @Test
    @DisplayName("HTTP: повреждённый multipart возвращает понятную JSON-ошибку")
    void rejectsMalformedMultipart() throws Exception {
        var response = send(request(ApiPaths.ARTIFACTS)
                .header("Content-Type", "multipart/form-data")
                .POST(HttpRequest.BodyPublishers.ofString("not-a-multipart-body")).build());

        assertError(response, ErrorCode.INVALID_REQUEST);
        assertNothingStored();
    }

    @ParameterizedTest
    @ValueSource(strings = {"../work.zip", "folder/work.zip", ".", "..", ""})
    @DisplayName("HTTP: опасное или пустое имя отклоняется без записи файла и метаданных")
    void rejectsUnsafeFilename(String filename) throws Exception {
        assertError(upload(filename, "application/zip", new byte[]{1}), ErrorCode.INVALID_REQUEST);
        assertNothingStored();
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-mime", "*/*", "application/*"})
    @DisplayName("HTTP: некорректный или шаблонный MIME-тип не попадает в метаданные")
    void rejectsInvalidContentType(String contentType) throws Exception {
        assertError(upload("work.zip", contentType, new byte[]{1}), ErrorCode.INVALID_REQUEST);
        assertNothingStored();
    }

    @Test
    @DisplayName("HTTP: отсутствие части file возвращает 400 с именем проблемного поля")
    void requiresFilePart() throws Exception {
        var response = send(request(ApiPaths.ARTIFACTS)
                .header("Content-Type", "multipart/form-data; boundary=missing-file")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "--missing-file\r\nContent-Disposition: form-data; name=\"other\"\r\n\r\nvalue\r\n--missing-file--\r\n"
                )).build());

        var error = assertError(response, ErrorCode.INVALID_REQUEST);
        assertThat(error.violations()).anySatisfy(violation -> assertThat(violation.field()).isEqualTo("file"));
        assertNothingStored();
    }

    @Test
    @DisplayName("HTTP: неверный Content-Type запроса возвращает 415")
    void rejectsNonMultipartRequest() throws Exception {
        var response = send(request(ApiPaths.ARTIFACTS)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build());

        assertError(response, ErrorCode.UNSUPPORTED_MEDIA_TYPE);
    }

    @Test
    @DisplayName("HTTP: неизвестный UUID возвращает 404 и для метаданных, и для файла")
    void returnsNotFoundForUnknownArtifact() throws Exception {
        var path = ApiPaths.ARTIFACTS + "/" + UUID.randomUUID();

        assertError(get(path), ErrorCode.NOT_FOUND);
        assertError(get(path + "/content"), ErrorCode.NOT_FOUND);
    }

    @Test
    @DisplayName("HTTP: неверный UUID возвращает 400 с пояснением для параметра")
    void rejectsMalformedUuid() throws Exception {
        var error = assertError(get(ApiPaths.ARTIFACTS + "/not-a-uuid"), ErrorCode.INVALID_REQUEST);

        assertThat(error.violations()).anySatisfy(violation -> assertThat(violation.field()).isEqualTo("artifactId"));
    }

    @Test
    @DisplayName("HTTP: неизвестный путь тоже использует единый формат ошибки")
    void unknownPathUsesErrorEnvelope() throws Exception {
        assertError(get("/internal/unknown"), ErrorCode.NOT_FOUND);
    }

    @Test
    @DisplayName("HTTP: неверный метод возвращает 405, сохраняя заголовок Allow")
    void preservesMethodNotAllowedStatus() throws Exception {
        var response = send(request(ApiPaths.ARTIFACTS).PUT(HttpRequest.BodyPublishers.noBody()).build());

        assertError(response, ErrorCode.METHOD_NOT_ALLOWED);
        assertThat(response.headers().firstValue("Allow").orElseThrow()).contains("POST");
    }

    @Test
    @DisplayName("HTTP: неподдерживаемый Accept возвращает JSON-ошибку с кодом 406")
    void rejectsUnsupportedResponseFormat() throws Exception {
        var response = send(request(ApiPaths.ARTIFACTS + "/" + UUID.randomUUID())
                .header("Accept", "application/xml").GET().build());

        assertError(response, ErrorCode.NOT_ACCEPTABLE);
    }

    @Test
    @DisplayName("HTTP: если метаданные есть, а файл потерян, возвращается 500 без внутренних путей")
    void missingPhysicalFileIsServerError() throws Exception {
        var artifact = mapper.readValue(upload("work.zip", "application/zip", new byte[]{1}).body(), ArtifactResponse.class);
        Files.delete(directory.resolve("artifacts").resolve(artifact.artifactId().toString()));

        var response = get(ApiPaths.ARTIFACTS + "/" + artifact.artifactId() + "/content");

        assertError(response, ErrorCode.INTERNAL_ERROR);
        assertThat(new String(response.body(), StandardCharsets.UTF_8)).doesNotContain(directory.toString());
    }

    @Test
    @DisplayName("HTTP: подмена файла символической ссылкой не раскрывает чужое содержимое")
    void symlinkDoesNotExposeExternalContent() throws Exception {
        var artifact = mapper.readValue(upload("work.zip", "application/zip", new byte[]{1}).body(), ArtifactResponse.class);
        var path = directory.resolve("artifacts").resolve(artifact.artifactId().toString());
        Files.delete(path);
        var external = Files.writeString(directory.resolve("external.txt"), "PRIVATE-CONTENT");
        Files.createSymbolicLink(path, external);

        var response = get(ApiPaths.ARTIFACTS + "/" + artifact.artifactId() + "/content");

        assertError(response, ErrorCode.INTERNAL_ERROR);
        assertThat(new String(response.body(), StandardCharsets.UTF_8)).doesNotContain("PRIVATE-CONTENT");
        assertThat(Files.readString(external)).isEqualTo("PRIVATE-CONTENT");
    }

    private HttpResponse<byte[]> upload(String filename, String contentType, byte[] content) throws Exception {
        var boundary = "vyshbuild-" + UUID.randomUUID();
        var body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + filename + "\"\r\n").getBytes(StandardCharsets.UTF_8));
        if (contentType != null) {
            body.write(("Content-Type: " + contentType + "\r\n").getBytes(StandardCharsets.UTF_8));
        }
        body.write("\r\n".getBytes(StandardCharsets.UTF_8));
        body.write(content);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return send(request(ApiPaths.ARTIFACTS)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build());
    }

    private HttpResponse<byte[]> get(String path) throws Exception {
        return send(request(path).GET().build());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10));
    }

    private HttpResponse<byte[]> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private ApiError assertError(HttpResponse<byte[]> response, ErrorCode code) {
        assertThat(response.statusCode()).isEqualTo(code.httpStatus());
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/json");
        var error = mapper.readValue(response.body(), ApiError.class);
        assertThat(error.code()).isEqualTo(code);
        assertThat(error.status()).isEqualTo(response.statusCode());
        assertThat(error.timestamp()).isNotNull();
        assertThat(error.path()).startsWith("/internal/");
        assertThat(error.message()).isNotBlank();
        return error;
    }

    private void assertNothingStored() throws IOException {
        assertThat(repository.count()).isZero();
        var root = directory.resolve("artifacts");
        if (Files.exists(root)) {
            try (var files = Files.list(root)) {
                assertThat(files.toList()).isEmpty();
            }
        }
    }

    private void assertOnlyArtifact(UUID id) throws IOException {
        try (var files = Files.list(directory.resolve("artifacts"))) {
            assertThat(files.map(path -> path.getFileName().toString()).toList()).containsExactly(id.toString());
        }
    }
}
