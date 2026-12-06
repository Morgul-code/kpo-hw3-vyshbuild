package ru.hse.vyshbuild.gateway.controller;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ru.hse.vyshbuild.gateway.client.AnalysisClient;
import ru.hse.vyshbuild.gateway.client.StoreClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class VisualizationApiTest {
    @LocalServerPort
    private int port;
    @MockitoBean
    private StoreClient store;
    @MockitoBean
    private AnalysisClient analysis;

    @ParameterizedTest
    @ValueSource(strings = {"/", "/index.html"})
    void servesUiWithoutBusinessServices(String path) throws Exception {
        var response = get(path);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/html");
        assertThat(response.body()).contains("lang=\"ru\"", "ВышBuild", "id=\"upload-form\"", "id=\"assignment-form\"",
                "id=\"detail-panel\"", "/assets/app.js", "/assets/app.css", "type=\"module\"");
        assertThat(response.body()).doesNotContain("onclick=", "http://", "https://");
        assertSecurityHeaders(response);
        verifyNoInteractions(store, analysis);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/assets/app.js", "/assets/api.mjs", "/assets/ui.mjs"})
    void servesExecutableModulesWithCorrectTypeAndSecurityHeaders(String path) throws Exception {
        var response = get(path);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow())
                .isIn("text/javascript", "application/javascript");
        assertThat(response.body()).doesNotContain(".innerHTML", ".outerHTML", "eval(");
        assertSecurityHeaders(response);
        verifyNoInteractions(store, analysis);
    }

    @Test
    void servesLocalStyleAndIcon() throws Exception {
        var style = get("/assets/app.css");
        assertThat(style.statusCode()).isEqualTo(200);
        assertThat(style.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/css");
        assertThat(style.body()).contains("@media", ":focus-visible", "[hidden]");
        var icon = get("/assets/icon.svg");
        assertThat(icon.statusCode()).isEqualTo(200);
        assertThat(icon.headers().firstValue("Content-Type").orElseThrow()).startsWith("image/svg+xml");
        assertSecurityHeaders(style);
        assertSecurityHeaders(icon);
        verifyNoInteractions(store, analysis);
    }

    private HttpResponse<String> get(String path) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private void assertSecurityHeaders(HttpResponse<?> response) {
        assertThat(response.headers().firstValue("Content-Security-Policy").orElseThrow()).contains(
                "default-src 'none'", "script-src 'self'", "style-src 'self'", "connect-src 'self'",
                "base-uri 'none'", "frame-ancestors 'none'");
        assertThat(response.headers().firstValue("Content-Security-Policy").orElseThrow())
                .doesNotContain("'unsafe-inline'", "'unsafe-eval'");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("Referrer-Policy")).contains("no-referrer");
        assertThat(response.headers().firstValue("X-Frame-Options")).contains("DENY");
    }
}
