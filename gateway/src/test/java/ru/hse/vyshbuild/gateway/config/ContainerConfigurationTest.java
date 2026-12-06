package ru.hse.vyshbuild.gateway.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.YamlMapFactoryBean;
import org.springframework.core.io.FileSystemResource;

import static org.assertj.core.api.Assertions.assertThat;

class ContainerConfigurationTest {
    private final Path directory = Path.of(System.getProperty("deployment.directory"));

    @Test
    void composeDefinesThreeIndependentServicesAndDataVolumes() {
        var compose = compose();
        var services = map(compose.get("services"));
        assertThat(services.keySet()).containsExactlyInAnyOrder("gateway", "store", "analyze");
        var volumes = map(compose.get("volumes"));
        assertThat(volumes.keySet()).containsExactlyInAnyOrder("gateway-data", "store-data", "analyze-data");
        for (var name : services.keySet()) {
            var service = map(services.get(name));
            assertThat(service.get("volumes")).isEqualTo(List.of(name + "-data:/data"));
            assertThat(service).doesNotContainKey("container_name");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"gateway", "store", "analyze"})
    void servicesHaveResourceLimitsReadOnlyRootAndRestrictedPrivileges(String name) {
        var service = service(name);
        assertThat(service.get("read_only")).isEqualTo(true);
        assertThat(service.get("restart")).isEqualTo("unless-stopped");
        assertThat(service.get("stop_grace_period")).isEqualTo("30s");
        assertThat(service.get("cap_drop")).isEqualTo(List.of("ALL"));
        assertThat(service.get("security_opt")).isEqualTo(List.of("no-new-privileges:true"));
        assertThat(service.get("mem_limit")).isEqualTo("512m");
        assertThat(service.get("pids_limit")).isEqualTo(256);
        assertThat(service.get("tmpfs")).isEqualTo(List.of("/tmp:rw,noexec,nosuid,size=128m,mode=1777"));
        assertThat(service.get("networks")).isEqualTo(List.of("backend"));
        assertThat(map(service.get("environment")).get("JAVA_TOOL_OPTIONS").toString())
                .contains("MaxRAMPercentage", "ExitOnOutOfMemoryError");
        assertThat(service.get("ports").toString()).contains("127.0.0.1:").doesNotContain("0.0.0.0");
    }

    @Test
    void httpDependenciesUseComposeDnsAndWaitForHealthyStartup() {
        var gateway = service("gateway");
        var analyze = service("analyze");
        assertThat(map(gateway.get("environment"))).containsEntry("STORE_BASE_URL", "http://store:8081")
                .containsEntry("ANALYSIS_BASE_URL", "http://analyze:8082");
        assertThat(map(analyze.get("environment"))).containsEntry("STORE_BASE_URL", "http://store:8081");
        for (var dependency : List.of("store", "analyze")) {
            assertThat(map(map(gateway.get("depends_on")).get(dependency))).containsEntry("condition", "service_healthy");
        }
        assertThat(map(map(analyze.get("depends_on")).get("store"))).containsEntry("condition", "service_healthy");
        assertThat(service("store")).doesNotContainKey("depends_on");
    }

    @Test
    void databaseAndArtifactPathsArePersistentButArchiveScratchIsTemporary() {
        assertThat(map(service("gateway").get("environment"))).containsEntry("GATEWAY_DB_PATH", "/data/submissions");
        assertThat(map(service("store").get("environment"))).containsEntry("STORAGE_DB_PATH", "/data/metadata")
                .containsEntry("STORAGE_ROOT", "/data/artifacts");
        assertThat(map(service("analyze").get("environment"))).containsEntry("ANALYSIS_DB_PATH", "/data/reports")
                .containsEntry("ARCHIVE_TEMP_DIRECTORY", "/tmp/vyshbuild/archives");
    }

    @Test
    void uploadLimitsAreAlignedAcrossAllServices() {
        assertThat(map(service("store").get("environment")).get("STORAGE_MAX_FILE_SIZE")).isEqualTo("${MAX_UPLOAD_SIZE:-10MB}");
        assertThat(map(service("analyze").get("environment")).get("ARCHIVE_MAX_SIZE")).isEqualTo("${MAX_UPLOAD_SIZE:-10MB}");
        var gateway = map(service("gateway").get("environment"));
        assertThat(gateway.get("GATEWAY_MAX_UPLOAD_SIZE")).isEqualTo("${MAX_UPLOAD_SIZE:-10MB}");
        assertThat(gateway.get("GATEWAY_MAX_DOWNLOAD_SIZE")).isEqualTo("${MAX_UPLOAD_SIZE:-10MB}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"gateway", "file-storing-service", "file-analysis-service"})
    void dockerfilesBuildFromSourceAndRunOnlyJreAsNonRoot(String module) throws Exception {
        var dockerfile = Files.readString(directory.resolve(module).resolve("Dockerfile"));
        assertThat(dockerfile).contains("25-jdk-noble@sha256:", " AS build", "25-jre-noble@sha256:",
                "COPY . .", "./gradlew --no-daemon", ":" + module + ":bootJar",
                "USER 10001:10001", "HEALTHCHECK", "/actuator/health",
                "COPY --from=build /workspace/" + module + "/build/libs/*.jar /app/app.jar",
                "ENTRYPOINT [\"java\", \"-jar\", \"/app/app.jar\"]");
        assertThat(dockerfile).doesNotContain("COPY build/", "COPY gateway/build/", "USER root", "latest");
        var runtime = dockerfile.substring(dockerfile.lastIndexOf("\nFROM "));
        assertThat(runtime).doesNotContain("gradlew", "apt-get install -y --no-install-recommends openjdk");
        assertThat(dockerfile).contains("chown app:app /data", "sharing=locked");
        var digestLines = dockerfile.lines().filter(line -> line.startsWith("FROM ")).toList();
        assertThat(digestLines).hasSize(2).allSatisfy(line ->
                assertThat(line).matches("FROM eclipse-temurin:25-(?:jdk|jre)-noble@sha256:[a-f0-9]{64}(?: AS build)?"));
    }

    @Test
    void dockerContextExcludesLocalSecretsBuildOutputsAndDatabases() throws Exception {
        var exclusions = Set.copyOf(Files.readAllLines(directory.resolve(".dockerignore")));
        assertThat(exclusions).contains(".git", ".gradle", "**/build", ".env", ".env.*", "data", "**/data",
                "**/*.mv.db", "**/*.trace.db", ".idea", ".vscode");
    }

    private Map<String, Object> service(String name) {
        return map(map(compose().get("services")).get(name));
    }

    private Map<String, Object> compose() {
        var yaml = new YamlMapFactoryBean();
        yaml.setResources(new FileSystemResource(directory.resolve("compose.yaml")));
        return yaml.getObject();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }
}
