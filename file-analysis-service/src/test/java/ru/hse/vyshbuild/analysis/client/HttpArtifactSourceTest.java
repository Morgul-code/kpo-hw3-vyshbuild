package ru.hse.vyshbuild.analysis.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import ru.hse.vyshbuild.analysis.config.StoreClientProperties;
import ru.hse.vyshbuild.analysis.support.TestStoreServer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpArtifactSourceTest {
    @Test
    @DisplayName("Клиент читает бинарный поток по UUID и не возвращает поток за пределы соединения")
    void downloadsBinaryArtifact() throws IOException {
        try (var store = new TestStoreServer()) {
            store.binary(new byte[]{1, 2, 3});
            var id = UUID.randomUUID();

            var bytes = client(store).withContent(id, HttpArtifactSourceTest::readAll);

            assertThat(bytes).containsExactly((byte) 1, (byte) 2, (byte) 3);
            assertThat(store.lastPath()).isEqualTo("/internal/artifacts/" + id + "/content");
            assertThat(store.calls()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @MethodSource("statuses")
    @DisplayName("Статус Store преобразуется в типизированную ошибку, а не в содержимое проекта")
    void mapsUpstreamStatus(int status, ArtifactStoreException.Reason reason) throws IOException {
        try (var store = new TestStoreServer()) {
            store.use(exchange -> TestStoreServer.respond(exchange, status, "application/json", "private error".getBytes()));

            assertFailure(client(store), reason);
        }
    }

    static Stream<Arguments> statuses() {
        return Stream.of(
                Arguments.of(404, ArtifactStoreException.Reason.NOT_FOUND),
                Arguments.of(500, ArtifactStoreException.Reason.UNAVAILABLE),
                Arguments.of(503, ArtifactStoreException.Reason.UNAVAILABLE),
                Arguments.of(504, ArtifactStoreException.Reason.TIMEOUT),
                Arguments.of(204, ArtifactStoreException.Reason.BAD_RESPONSE)
        );
    }

    @Test
    @DisplayName("Редирект не позволяет Store перенаправить скачивание на другой адрес")
    void doesNotFollowRedirects() throws IOException {
        try (var store = new TestStoreServer(); var target = new TestStoreServer()) {
            target.binary(new byte[]{1});
            store.use(exchange -> {
                exchange.getResponseHeaders().set("Location", target.baseUrl().toString());
                TestStoreServer.respond(exchange, 302, null, new byte[0]);
            });

            assertFailure(client(store), ArtifactStoreException.Reason.BAD_RESPONSE);
            assertThat(target.calls()).isZero();
        }
    }

    @Test
    @DisplayName("Неверные Content-Type и Content-Encoding отклоняются до анализа")
    void rejectsWrongHeaders() throws IOException {
        try (var store = new TestStoreServer()) {
            store.use(exchange -> TestStoreServer.respond(exchange, 200, "application/json", "{}".getBytes()));
            assertFailure(client(store), ArtifactStoreException.Reason.BAD_RESPONSE);
            store.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Encoding", "gzip");
                TestStoreServer.respond(exchange, 200, "application/octet-stream", new byte[]{1});
            });
            assertFailure(client(store), ArtifactStoreException.Reason.BAD_RESPONSE);
        }
    }

    @Test
    @DisplayName("Ожидание заголовков и ожидание байтов тела имеют тайм-аут")
    void timesOutOnHeadersAndBody() throws IOException {
        try (var store = new TestStoreServer()) {
            store.use(exchange -> {
                TestStoreServer.pause(400);
                TestStoreServer.respond(exchange, 200, "application/octet-stream", new byte[]{1});
            });
            assertFailure(client(store, 100, 1000), ArtifactStoreException.Reason.TIMEOUT);
            store.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 1);
                exchange.getResponseBody().flush();
                TestStoreServer.pause(400);
                exchange.getResponseBody().write(1);
            });
            assertFailure(client(store, 100, 1000), ArtifactStoreException.Reason.TIMEOUT);
        }
    }

    @Test
    @DisplayName("Медленная отдача по байту не обходит общий временной бюджет")
    void enforcesTimeBudgetDuringSlowDownload() throws IOException {
        try (var store = new TestStoreServer()) {
            store.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 0);
                for (int i = 0; i < 10; i++) {
                    exchange.getResponseBody().write(i);
                    exchange.getResponseBody().flush();
                    TestStoreServer.pause(80);
                }
            });

            assertFailure(client(store, 500, 150), ArtifactStoreException.Reason.TIMEOUT);
        }
    }

    @Test
    @DisplayName("Оборванное тело не принимается за корректно переданный плохой ZIP")
    void detectsTruncatedResponseBody() throws IOException {
        try (var store = new TestStoreServer()) {
            store.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 10);
                exchange.getResponseBody().write(new byte[]{1, 2});
            });

            assertFailure(client(store), ArtifactStoreException.Reason.UNAVAILABLE);
        }
    }

    @Test
    @DisplayName("Отказ соединения возвращает UNAVAILABLE")
    void detectsUnavailableServer() throws IOException {
        var store = new TestStoreServer();
        var client = client(store);
        store.close();

        assertFailure(client, ArtifactStoreException.Reason.UNAVAILABLE);
    }

    @Test
    @DisplayName("Ошибка обработчика данных не маскируется сетевой ошибкой")
    void preservesCallbackFailure() throws IOException {
        try (var store = new TestStoreServer()) {
            store.binary(new byte[]{1});
            var failure = new IllegalStateException("local processing failed");

            assertThatThrownBy(() -> client(store).withContent(UUID.randomUUID(), input -> {
                throw failure;
            })).isSameAs(failure);
        }
    }

    @Test
    @DisplayName("При досрочном завершении не дочитывается большой или зависший остаток ответа")
    void closesWithoutDrainingUnusedBody() throws Exception {
        try (var store = new TestStoreServer(); var executor = Executors.newSingleThreadExecutor()) {
            store.use(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 1_000_000);
                exchange.getResponseBody().write(1);
                exchange.getResponseBody().flush();
                TestStoreServer.pause(2500);
            });
            var result = executor.submit(() -> client(store, 3000, 5000).withContent(UUID.randomUUID(), input -> {
                try {
                    return input.read();
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }));

            assertThat(result.get(1, TimeUnit.SECONDS)).isEqualTo(1);
        }
    }

    private static HttpArtifactSource client(TestStoreServer store) {
        return client(store, 1000, 3000);
    }

    private static HttpArtifactSource client(TestStoreServer store, long readMillis, long budgetMillis) {
        return new HttpArtifactSource(new StoreClientProperties(store.baseUrl(), Duration.ofSeconds(1),
                Duration.ofMillis(readMillis), Duration.ofMillis(budgetMillis)));
    }

    private static byte[] readAll(InputStream input) {
        try {
            return input.readAllBytes();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static void assertFailure(HttpArtifactSource client, ArtifactStoreException.Reason reason) {
        assertThatThrownBy(() -> client.withContent(UUID.randomUUID(), HttpArtifactSourceTest::readAll))
                .isInstanceOfSatisfying(ArtifactStoreException.class, exception ->
                        assertThat(exception.getReason()).isEqualTo(reason));
    }
}
