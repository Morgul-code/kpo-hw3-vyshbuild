package ru.hse.vyshbuild.gateway.client;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hse.vyshbuild.contracts.error.ErrorCode;
import ru.hse.vyshbuild.gateway.support.TestBusinessServer;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.hse.vyshbuild.gateway.client.GatewayServiceClientsTest.assertRemote;
import static ru.hse.vyshbuild.gateway.client.GatewayServiceClientsTest.bytes;
import static ru.hse.vyshbuild.gateway.client.GatewayServiceClientsTest.endpoint;
import static ru.hse.vyshbuild.gateway.client.GatewayServiceClientsTest.error;
import static ru.hse.vyshbuild.gateway.client.GatewayServiceClientsTest.store;
import static ru.hse.vyshbuild.gateway.client.GatewayServiceClientsTest.transport;

class GatewayTransportFailuresTest {
    @ParameterizedTest
    @MethodSource("errors")
    @DisplayName("Коды ошибок сохраняют семантику и неопределённость POST без раскрытия чужого сообщения")
    void mapsErrors(int status, ErrorCode upstream, ErrorCode expected, boolean unknown) throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 1024, 1024)) {
            server.use(exchange -> {
                exchange.getRequestBody().readAllBytes();
                TestBusinessServer.respond(exchange, status, "application/json", error(upstream));
            });

            assertRemote(() -> client.upload(new ArtifactUpload("work.zip", null,
                    new ByteArrayInputStream(new byte[]{1}))), RemoteService.STORE, expected, unknown);
            assertThat(server.calls()).isEqualTo(1);
        }
    }

    static Stream<Arguments> errors() {
        return Stream.of(
                Arguments.of(400, ErrorCode.INVALID_REQUEST, ErrorCode.INVALID_REQUEST, false),
                Arguments.of(404, ErrorCode.NOT_FOUND, ErrorCode.NOT_FOUND, false),
                Arguments.of(409, ErrorCode.CONFLICT, ErrorCode.CONFLICT, false),
                Arguments.of(413, ErrorCode.PAYLOAD_TOO_LARGE, ErrorCode.PAYLOAD_TOO_LARGE, false),
                Arguments.of(415, ErrorCode.UNSUPPORTED_FILE_TYPE, ErrorCode.UNSUPPORTED_FILE_TYPE, false),
                Arguments.of(500, ErrorCode.INTERNAL_ERROR, ErrorCode.DEPENDENCY_UNAVAILABLE, true),
                Arguments.of(502, ErrorCode.DEPENDENCY_BAD_RESPONSE, ErrorCode.DEPENDENCY_BAD_RESPONSE, true),
                Arguments.of(503, ErrorCode.DEPENDENCY_UNAVAILABLE, ErrorCode.DEPENDENCY_UNAVAILABLE, true),
                Arguments.of(504, ErrorCode.DEPENDENCY_TIMEOUT, ErrorCode.DEPENDENCY_TIMEOUT, true)
        );
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("JSON ограничен по заголовку и по фактически прочитанным байтам")
    void limitsJsonResponse(boolean chunked) throws IOException {
        try (var server = new TestBusinessServer();
             var client = new HttpStoreClient(transport(server, RemoteService.STORE, 8), 1024, 1024)) {
            server.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, chunked ? 0 : 20);
                exchange.getResponseBody().write(new byte[20]);
            });

            assertRemote(() -> client.metadata(UUID.randomUUID()), RemoteService.STORE,
                    ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "not-json", "{\"artifactId\":null}"})
    @DisplayName("Повреждённые или неполные DTO не считаются успешным ответом")
    void rejectsMalformedJson(String body) throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 1024, 1024)) {
            server.use(exchange -> TestBusinessServer.respond(exchange, 200, "application/json", body.getBytes()));
            assertRemote(() -> client.metadata(UUID.randomUUID()), RemoteService.STORE,
                    ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
        }
    }

    @Test
    @DisplayName("Редиректы и автоматическая HTTP-компрессия не меняют адрес или формат ответа")
    void rejectsRedirectAndEncoding() throws IOException {
        try (var server = new TestBusinessServer(); var target = new TestBusinessServer();
             var client = store(server, 1024, 1024)) {
            server.use(exchange -> {
                exchange.getResponseHeaders().set("Location", target.baseUrl().toString());
                TestBusinessServer.respond(exchange, 302, null, new byte[0]);
            });
            assertRemote(() -> client.metadata(UUID.randomUUID()), RemoteService.STORE,
                    ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
            assertThat(target.calls()).isZero();
            server.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Encoding", "gzip");
                TestBusinessServer.respond(exchange, 200, "application/octet-stream", new byte[]{1});
            });
            assertRemote(() -> client.withContent(UUID.randomUUID(), GatewayServiceClientsTest::bytes),
                    RemoteService.STORE, ErrorCode.DEPENDENCY_BAD_RESPONSE, false);
        }
    }

    @Test
    @DisplayName("Ожидание заголовков и тела завершается по read timeout")
    void limitsHeadersAndBodyWait() throws IOException {
        try (var server = new TestBusinessServer(); var client = timed(server, 100, 1000, 1000)) {
            server.use(exchange -> {
                TestBusinessServer.pause(400);
                TestBusinessServer.respond(exchange, 200, "application/json", "{}".getBytes());
            });
            assertRemote(() -> client.metadata(UUID.randomUUID()), RemoteService.STORE,
                    ErrorCode.DEPENDENCY_TIMEOUT, false);
            server.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                TestBusinessServer.pause(400);
                exchange.getResponseBody().write('}');
            });
            assertRemote(() -> client.metadata(UUID.randomUUID()), RemoteService.STORE,
                    ErrorCode.DEPENDENCY_TIMEOUT, false);
        }
    }

    @Test
    @DisplayName("Общий call timeout ограничивает медленную отдачу, даже когда read timeout не истекает")
    void limitsWholeCall() throws IOException {
        try (var server = new TestBusinessServer(); var client = timed(server, 1000, 1000, 200)) {
            server.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 0);
                for (int i = 0; i < 10; i++) {
                    exchange.getResponseBody().write(i);
                    exchange.getResponseBody().flush();
                    TestBusinessServer.pause(80);
                }
            });

            assertRemote(() -> client.withContent(UUID.randomUUID(), GatewayServiceClientsTest::bytes),
                    RemoteService.STORE, ErrorCode.DEPENDENCY_TIMEOUT, false);
        }
    }

    @Test
    @DisplayName("Не читающий Store не блокирует потоковую POST-загрузку бесконечно")
    void limitsUploadWriteTime() throws IOException {
        try (var server = new TestBusinessServer(); var client = timed(server, 1000, 100, 1500)) {
            server.use(exchange -> TestBusinessServer.pause(5000));
            var source = new InputStream() {
                private long produced;

                @Override
                public int read() {
                    return produced++ < 50L * 1024 * 1024 ? 1 : -1;
                }

                @Override
                public int read(byte[] bytes, int offset, int length) {
                    long remaining = 50L * 1024 * 1024 - produced;
                    if (remaining <= 0) {
                        return -1;
                    }
                    int count = (int) Math.min(length, remaining);
                    Arrays.fill(bytes, offset, offset + count, (byte) 1);
                    produced += count;
                    return count;
                }
            };

            assertRemote(() -> client.upload(new ArtifactUpload("work.zip", null, source)),
                    RemoteService.STORE, ErrorCode.DEPENDENCY_TIMEOUT, true);
            assertThat(source.produced).isLessThan(50L * 1024 * 1024);
        }
    }

    @Test
    @DisplayName("Обрыв скачивания — ошибка зависимости, а не успешное получение короткого файла")
    void detectsTruncatedDownload() throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 1024, 1024)) {
            server.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 10);
                exchange.getResponseBody().write(new byte[]{1});
            });

            assertRemote(() -> client.withContent(UUID.randomUUID(), GatewayServiceClientsTest::bytes),
                    RemoteService.STORE, ErrorCode.DEPENDENCY_UNAVAILABLE, false);
        }
    }

    @Test
    @DisplayName("skip не обходит лимит бинарного потока; исключение callback не маскируется")
    void preservesStreamLimitsAndCallbackErrors() throws IOException {
        try (var server = new TestBusinessServer(); var client = store(server, 1024, 4)) {
            server.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(new byte[5]);
            });
            assertRemote(() -> client.withContent(UUID.randomUUID(), input -> {
                try {
                    return input.skip(5);
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }), RemoteService.STORE, ErrorCode.PAYLOAD_TOO_LARGE, false);

            var local = new IllegalStateException("local callback failed");
            assertThatThrownBy(() -> client.withContent(UUID.randomUUID(), input -> {
                throw local;
            })).isSameAs(local);
        }
    }

    @Test
    @DisplayName("Досрочное завершение не дочитывает зависший остаток большого тела")
    void closesUnusedBodyPromptly() throws Exception {
        try (var server = new TestBusinessServer(); var client = timed(server, 8000, 1000, 10000);
             var executor = Executors.newSingleThreadExecutor()) {
            server.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(1);
                exchange.getResponseBody().flush();
                TestBusinessServer.pause(6000);
            });
            var result = executor.submit(() -> client.withContent(UUID.randomUUID(), input -> {
                try {
                    return input.read();
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }));

            assertThat(result.get(2, TimeUnit.SECONDS)).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Отказ соединения после POST имеет неопределённый результат и не повторяется")
    void marksUnknownPostOutcome() throws IOException {
        var server = new TestBusinessServer();
        try (var client = store(server, 1024, 1024)) {
            server.close();
            assertRemote(() -> client.upload(new ArtifactUpload("work.zip", null, new ByteArrayInputStream(new byte[]{1}))),
                    RemoteService.STORE, ErrorCode.DEPENDENCY_UNAVAILABLE, true);
        }
    }

    private static HttpStoreClient timed(TestBusinessServer server, long read, long write, long call) {
        var transport = new GatewayHttpTransport(RemoteService.STORE, endpoint(server, read, write, call),
                1024 * 1024, JsonMapper.builder().build());
        return new HttpStoreClient(transport, 64L * 1024 * 1024, 1024 * 1024);
    }
}
