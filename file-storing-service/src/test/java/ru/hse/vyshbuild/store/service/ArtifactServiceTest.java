package ru.hse.vyshbuild.store.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import ru.hse.vyshbuild.store.domain.ArtifactEntity;
import ru.hse.vyshbuild.store.repository.ArtifactRepository;
import ru.hse.vyshbuild.store.storage.FileStorage;
import ru.hse.vyshbuild.store.storage.FileStorageException;
import ru.hse.vyshbuild.store.storage.StagedFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class ArtifactServiceTest {
    @TempDir
    private static Path directory;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("storage.root", () -> directory.resolve("artifacts").toString());
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:artifact-service-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE");
    }

    @Autowired
    private ArtifactService service;

    @MockitoSpyBean
    private ArtifactRepository repository;

    @MockitoSpyBean
    private FileStorage storage;

    @AfterEach
    void cleanUp() throws IOException {
        reset(repository, storage);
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
    @DisplayName("Сервис использует фактический размер и возвращает уже закоммиченные метаданные")
    void commitsMetadataAndFile() throws IOException {
        var response = service.store("work.zip", "application/zip", new ByteArrayInputStream(new byte[]{1, 2, 3}));

        assertThat(response.size()).isEqualTo(3);
        assertThat(repository.findById(response.artifactId())).isPresent();
        try (var download = service.open(response.artifactId())) {
            assertThat(download.metadata()).isEqualTo(response);
            assertThat(download.content().readAllBytes()).containsExactly((byte) 1, (byte) 2, (byte) 3);
        }
    }

    @Test
    @DisplayName("Ошибка записи метаданных не оставляет ни артефакт, ни временный файл")
    void cleansUpWhenDatabaseSaveFails() throws IOException {
        doThrow(new DataIntegrityViolationException("database failure"))
                .when(repository).saveAndFlush(any(ArtifactEntity.class));

        assertThatThrownBy(() -> service.store("work.zip", "application/zip", new ByteArrayInputStream(new byte[]{1})))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertNothingStored();
    }

    @Test
    @DisplayName("Ошибка публикации файла откатывает уже записанные в транзакции метаданные")
    void rollsBackMetadataWhenPublicationFails() throws IOException {
        replaceStagedFile(true);

        assertThatThrownBy(() -> service.store("work.zip", "application/zip", new ByteArrayInputStream(new byte[]{1})))
                .isInstanceOf(FileStorageException.class)
                .hasMessage("publication failed");

        assertNothingStored();
    }

    @Test
    @DisplayName("При откате после публикации удаляется файл, а метаданные не коммитятся")
    void compensatesPublishedFileOnRollback() throws IOException {
        replaceStagedFile(false);

        assertThatThrownBy(() -> service.store("work.zip", "application/zip", new ByteArrayInputStream(new byte[]{1})))
                .isInstanceOf(FileStorageException.class)
                .hasMessage("close failed");

        assertNothingStored();
    }

    private void replaceStagedFile(boolean failPublication) {
        doAnswer(invocation -> {
            var actual = (StagedFile) invocation.callRealMethod();
            return new StagedFile() {
                private boolean closeFailed;

                @Override
                public long size() {
                    return actual.size();
                }

                @Override
                public void commit(UUID artifactId) {
                    if (failPublication) {
                        throw new FileStorageException(FileStorageException.Reason.IO_ERROR, "publication failed");
                    }
                    actual.commit(artifactId);
                }

                @Override
                public void close() {
                    actual.close();
                    if (!failPublication && !closeFailed) {
                        closeFailed = true;
                        throw new FileStorageException(FileStorageException.Reason.IO_ERROR, "close failed");
                    }
                }
            };
        }).when(storage).stage(any());
    }

    private void assertNothingStored() throws IOException {
        assertThat(repository.count()).isZero();
        try (var files = Files.list(directory.resolve("artifacts"))) {
            assertThat(files.toList()).isEmpty();
        }
    }
}
