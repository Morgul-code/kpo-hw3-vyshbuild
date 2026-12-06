package ru.hse.vyshbuild.gateway.controller;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hse.vyshbuild.contracts.ApiPaths;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class PostmanCollectionTest {
    private final Path directory = Path.of(System.getProperty("postman.directory"));
    private final Path fixtures = Path.of(System.getProperty("postman.fixtures"));
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void declaresPostman21CollectionAndMatchingEnvironment() throws Exception {
        var collection = collection();
        assertThat(collection.path("info").path("schema").stringValue())
                .isEqualTo("https://schema.getpostman.com/json/collection/v2.1.0/collection.json");
        assertThat(collection.path("item").size()).isEqualTo(7);
        assertThat(requests(collection).size()).isEqualTo(35);
        var environment = environment();
        assertThat(environment.path("_postman_variable_scope").stringValue()).isEqualTo("environment");
        assertThat(value(environment, "gatewayUrl")).isEqualTo("http://localhost:8080");
        assertThat(value(environment, "storeUrl")).isEqualTo("http://localhost:8081");
        assertThat(value(environment, "analysisUrl")).isEqualTo("http://localhost:8082");
        assertThat(value(environment, "failurePhase")).isEqualTo("skip");
    }

    @Test
    void coversEveryBusinessApiMethodAndPathFromContracts() throws Exception {
        var actual = new HashSet<String>();
        for (var item : requests(collection())) {
            var request = item.path("request");
            var path = request.path("url").stringValue()
                    .replaceAll("\\{\\{(?:gatewayUrl|storeUrl|analysisUrl)}}", "")
                    .replaceAll("\\{\\{(?:submissionId|redSubmissionId|failureSubmissionId)}}", "{submissionId}")
                    .replaceAll("\\{\\{(?:artifactId|storeArtifactId)}}", "{artifactId}")
                    .replace("{{reportId}}", "{reportId}")
                    .replace("{{assignmentId}}", "{assignmentId}");
            actual.add(request.path("method").stringValue() + " " + path);
        }
        assertThat(actual).contains(
                "POST " + ApiPaths.SUBMISSIONS, "GET " + ApiPaths.SUBMISSION,
                "POST " + ApiPaths.SUBMISSION_RETRY, "GET " + ApiPaths.SUBMISSION_REPORT,
                "GET " + ApiPaths.ASSIGNMENT_REPORTS, "GET " + ApiPaths.ASSIGNMENT_SUMMARY,
                "POST " + ApiPaths.ARTIFACTS, "GET " + ApiPaths.ARTIFACT, "GET " + ApiPaths.ARTIFACT_CONTENT,
                "POST " + ApiPaths.ANALYSES, "GET " + ApiPaths.BUILD_REPORT,
                "GET " + ApiPaths.BUILD_REPORT_BY_SUBMISSION, "GET " + ApiPaths.BUILD_REPORTS_BY_ASSIGNMENT);
    }

    @Test
    void filePartsUseExistingPortableFixtures() throws Exception {
        int fileParts = 0;
        var root = directory.getParent();
        for (var item : requests(collection())) {
            var request = item.path("request");
            if (!request.has("body") || !"formdata".equals(request.path("body").path("mode").stringValue())) {
                continue;
            }
            for (var header : request.path("header")) {
                assertThat(header.path("key").stringValue()).isNotEqualToIgnoringCase("Content-Type");
            }
            for (var part : request.path("body").path("formdata")) {
                if ("metadata".equals(part.path("key").stringValue())) {
                    assertThat(part.path("type").stringValue()).isEqualTo("text");
                    assertThat(part.path("contentType").stringValue()).isEqualTo("application/json");
                }
                if ("file".equals(part.path("type").stringValue())) {
                    var source = Path.of(part.path("src").stringValue());
                    assertThat(source.isAbsolute()).isFalse();
                    var file = root.resolve(source).normalize();
                    assertThat(file.startsWith(root)).isTrue();
                    assertThat(Files.isRegularFile(file)).as("Fixture %s exists", source).isTrue();
                    fileParts++;
                }
            }
        }
        assertThat(fileParts).isEqualTo(9);
    }

    @Test
    void manualFaultRequestsAreOptInAndDoNotSendBackgroundRequests() throws Exception {
        var collection = collection();
        for (int folder = 0; folder < collection.path("item").size(); folder++) {
            for (var item : collection.path("item").get(folder).path("item")) {
                var scripts = scripts(item);
                assertThat(scripts).doesNotContain("pm.sendRequest", "setNextRequest", "eval(");
                if (folder == 6) {
                    assertThat(scripts).contains("failurePhase", "pm.execution.skipRequest()");
                } else {
                    assertThat(scripts).doesNotContain("skipRequest");
                }
            }
        }
        assertThat(scripts(collection)).contains("Единый ApiError", "error.status", "error.violations");
    }

    @Test
    void environmentContainsNoStaleRuntimeIdsOrUserSpecificPaths() throws Exception {
        var environment = environment();
        var keys = new HashSet<String>();
        for (var variable : environment.path("values")) {
            var key = variable.path("key").stringValue();
            assertThat(keys.add(key)).as("Unique variable %s", key).isTrue();
            assertThat(variable.path("enabled").booleanValue()).isTrue();
            if (Set.of("submissionId", "artifactId", "reportId", "redSubmissionId", "redReportId",
                    "storeArtifactId", "failureSubmissionId", "failureArtifactId").contains(key)) {
                assertThat(variable.path("value").stringValue()).isEmpty();
            }
            assertThat(variable.path("value").stringValue()).doesNotContain("/Users/", "Bearer ", "password");
        }
    }

    @Test
    void retryRequestsHaveNoFileOrBody() throws Exception {
        for (var item : requests(collection())) {
            var request = item.path("request");
            if (request.path("url").stringValue().endsWith("/retry")) {
                assertThat(request.path("method").stringValue()).isEqualTo("POST");
                assertThat(request.has("body")).isFalse();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"passed.zip", "failed.zip"})
    void generatedArchivesAreValidAndHaveExpectedContent(String name) throws Exception {
        try (var zip = new ZipFile(fixtures.resolve(name).toFile())) {
            var names = zip.stream().map(entry -> entry.getName()).toList();
            assertThat(names).doesNotContain("README", "README.md");
            if (name.equals("passed.zip")) {
                assertThat(names).contains("pom.xml", "src/main/java/demo/Main.java");
            } else {
                assertThat(names).contains("notes.txt");
                assertThat(names).noneMatch(path -> path.endsWith(".java") || path.endsWith("pom.xml"));
            }
            for (var entry : zip.stream().filter(entry -> !entry.isDirectory()).toList()) {
                try (var input = zip.getInputStream(entry)) {
                    assertThat(input.readAllBytes()).isNotEmpty();
                }
            }
        }
    }

    @Test
    void generatedNegativeFixturesHaveDeliberateSizesAndContents() throws Exception {
        assertThat(Files.size(fixtures.resolve("oversized.zip"))).isEqualTo(10L * 1024 * 1024 + 1);
        assertThat(Files.readString(fixtures.resolve("corrupt.zip"))).startsWith("This is not a ZIP");
    }

    private JsonNode collection() throws Exception {
        return mapper.readTree(Files.readString(directory.resolve("vyshbuild.postman_collection.json")));
    }

    private JsonNode environment() throws Exception {
        return mapper.readTree(Files.readString(directory.resolve("local.postman_environment.json")));
    }

    private static ArrayList<JsonNode> requests(JsonNode collection) {
        var result = new ArrayList<JsonNode>();
        for (var folder : collection.path("item")) {
            for (var item : folder.path("item")) {
                result.add(item);
            }
        }
        return result;
    }

    private static String value(JsonNode environment, String name) {
        for (var variable : environment.path("values")) {
            if (variable.path("key").stringValue().equals(name)) {
                return variable.path("value").stringValue();
            }
        }
        throw new AssertionError("Missing environment variable: " + name);
    }

    private static String scripts(JsonNode node) {
        var result = new StringBuilder();
        for (var event : node.path("event")) {
            for (var line : event.path("script").path("exec")) {
                result.append(line.stringValue()).append('\n');
            }
        }
        return result.toString();
    }
}
