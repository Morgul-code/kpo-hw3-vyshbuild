package ru.hse.vyshbuild.gateway.repository;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hse.vyshbuild.gateway.support.H2CommitProbe;

import static org.assertj.core.api.Assertions.assertThat;

class H2CommitDurabilityTest {
    @TempDir
    private Path directory;

    @Test
    @DisplayName("Настройки файловой H2 сохраняют commit при немедленном SIGKILL дочерней JVM")
    void committedDataSurvivesKilledWriter() throws Exception {
        var properties = new Properties();
        try (var input = getClass().getResourceAsStream("/application.properties")) {
            properties.load(input);
        }
        var url = properties.getProperty("spring.datasource.url")
                .replace("${GATEWAY_DB_PATH:./data/gateway/submissions}", directory.resolve("database").toString());
        var classes = Path.of(H2CommitProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var driver = Path.of(Class.forName("org.h2.Driver").getProtectionDomain().getCodeSource().getLocation().toURI());
        var classpath = classes + System.getProperty("path.separator") + driver;
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath, H2CommitProbe.class.getName(), url)
                .redirectError(directory.resolve("writer-error.log").toFile()).start();
        try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
             var executor = Executors.newSingleThreadExecutor()) {
            try {
                var ready = executor.submit(reader::readLine);
                assertThat(ready.get(15, TimeUnit.SECONDS)).isEqualTo("COMMITTED");
            } finally {
                process.destroyForcibly();
                assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
        try (var connection = DriverManager.getConnection(url, "sa", "");
             var statement = connection.createStatement();
             var values = statement.executeQuery("SELECT id FROM committed_value")) {
            assertThat(values.next()).isTrue();
            assertThat(values.getInt(1)).isEqualTo(42);
            assertThat(values.next()).isFalse();
        }
    }
}
