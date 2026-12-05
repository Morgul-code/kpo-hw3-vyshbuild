package ru.hse.vyshbuild.store.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.hse.vyshbuild.store.storage.FileStorageException.Reason;

class LocalFileStorageTest {
    @TempDir
    private Path directory;

    @Test
    @DisplayName("Файл публикуется под UUID и читается без изменения байтов")
    void storesAndReadsContent() throws IOException {
        var root = directory.resolve("artifacts");
        var storage = new LocalFileStorage(root, 1024);
        var id = UUID.randomUUID();
        var content = "исходники".getBytes(StandardCharsets.UTF_8);

        try (var source = new ByteArrayInputStream(content); var staged = storage.stage(source)) {
            assertThat(staged.size()).isEqualTo(content.length);
            assertThat(root.resolve(id.toString())).doesNotExist();
            staged.commit(id);
        }

        try (var input = storage.open(id)) {
            assertThat(input.readAllBytes()).isEqualTo(content);
        }
        assertThat(files(root)).containsExactly(id.toString());
    }

    @Test
    @DisplayName("Файлы доступны новому экземпляру хранилища с тем же каталогом")
    void survivesStorageRecreation() throws IOException {
        var root = directory.resolve("artifacts");
        var id = UUID.randomUUID();
        var first = new LocalFileStorage(root, 1024);
        try (var staged = first.stage(bytes("content"))) {
            staged.commit(id);
        }

        var second = new LocalFileStorage(root, 1024);
        try (var input = second.open(id)) {
            assertThat(input.readAllBytes()).isEqualTo("content".getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    @DisplayName("Отказ от публикации удаляет временный файл; повторное закрытие безопасно")
    void discardsUncommittedFile() throws IOException {
        var storage = new LocalFileStorage(directory, 1024);
        var staged = storage.stage(bytes("content"));
        assertThat(files(directory)).hasSize(1);

        staged.close();
        staged.close();

        assertThat(files(directory)).isEmpty();
        assertThatIllegalStateException().isThrownBy(() -> staged.commit(UUID.randomUUID()));
    }

    @Test
    @DisplayName("До commit артефакт недоступен для чтения")
    void doesNotExposeStagedFile() {
        var storage = new LocalFileStorage(directory, 1024);
        var id = UUID.randomUUID();
        try (var staged = storage.stage(bytes("content"))) {
            assertThat(staged.size()).isEqualTo(7);
            assertFailure(Reason.NOT_FOUND, () -> storage.open(id));
        }
    }

    @Test
    @DisplayName("Файл ровно на границе лимита принимается, превышение очищает временные данные")
    void enforcesActualSizeLimit() throws IOException {
        var storage = new LocalFileStorage(directory, 4);
        try (var staged = storage.stage(bytes("1234"))) {
            assertThat(staged.size()).isEqualTo(4);
        }

        assertFailure(Reason.TOO_LARGE, () -> storage.stage(bytes("12345")));
        assertThat(files(directory)).isEmpty();
    }

    @Test
    @DisplayName("Размер считается по потоку, а не по доступным байтам или переданной метаинформации")
    void doesNotTrustAvailable() throws IOException {
        var storage = new LocalFileStorage(directory, 4);
        var source = new ByteArrayInputStream("12345".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public int available() {
                return 0;
            }
        };

        assertFailure(Reason.TOO_LARGE, () -> storage.stage(source));
        assertThat(files(directory)).isEmpty();
    }

    @Test
    @DisplayName("Чтение потока блоками тоже не позволяет превысить лимит")
    void enforcesLimitAcrossMultipleBuffers() throws IOException {
        var storage = new LocalFileStorage(directory, 8192);

        assertFailure(Reason.TOO_LARGE, () -> storage.stage(new ByteArrayInputStream(new byte[8193])));
        assertThat(files(directory)).isEmpty();
    }

    @Test
    @DisplayName("Пустой файл допустим для хранения; оценка его содержимого относится к анализу")
    void storesEmptyFile() throws IOException {
        var storage = new LocalFileStorage(directory, 1024);
        var id = UUID.randomUUID();
        try (var staged = storage.stage(bytes(""))) {
            assertThat(staged.size()).isZero();
            staged.commit(id);
        }

        try (var input = storage.open(id)) {
            assertThat(input.read()).isEqualTo(-1);
        }
    }

    @Test
    @DisplayName("Сбой чтения сохраняет исходную причину и не оставляет частичный файл")
    void cleansUpAfterInputFailure() throws IOException {
        var storage = new LocalFileStorage(directory, 1024);
        var source = new InputStream() {
            private int count;

            @Override
            public int read() throws IOException {
                if (count++ == 0) {
                    return 'a';
                }
                throw new IOException("source failed");
            }
        };

        assertThatThrownBy(() -> storage.stage(source))
                .isInstanceOfSatisfying(FileStorageException.class, exception ->
                        assertThat(exception.getReason()).isEqualTo(Reason.IO_ERROR))
                .hasCauseInstanceOf(IOException.class);
        assertThat(files(directory)).isEmpty();
    }

    @Test
    @DisplayName("Непроверяемое исключение источника тоже не оставляет временный файл")
    void cleansUpAfterRuntimeFailure() throws IOException {
        var storage = new LocalFileStorage(directory, 1024);
        var failure = new IllegalStateException("source failed");
        var source = new InputStream() {
            @Override
            public int read() {
                throw failure;
            }
        };

        assertThatThrownBy(() -> storage.stage(source)).isSameAs(failure);
        assertThat(files(directory)).isEmpty();
    }

    @Test
    @DisplayName("Хранилище не закрывает входной поток, принадлежащий вызывающему коду")
    void leavesInputOwnershipToCaller() {
        var source = new ByteArrayInputStream(new byte[1]) {
            private boolean closed;

            @Override
            public void close() {
                closed = true;
            }
        };
        var storage = new LocalFileStorage(directory, 1024);

        try (var staged = storage.stage(source)) {
            assertThat(staged.size()).isEqualTo(1);
            assertThat(source.closed).isFalse();
        }
        assertThat(source.closed).isFalse();
    }

    @Test
    @DisplayName("Повторный UUID не перезаписывает ранее опубликованные байты")
    void rejectsOverwrite() throws IOException {
        var storage = new LocalFileStorage(directory, 1024);
        var id = UUID.randomUUID();
        try (var first = storage.stage(bytes("original"))) {
            first.commit(id);
        }

        try (var second = storage.stage(bytes("replacement"))) {
            assertFailure(Reason.ALREADY_EXISTS, () -> second.commit(id));
        }

        try (var input = storage.open(id)) {
            assertThat(input.readAllBytes()).isEqualTo("original".getBytes(StandardCharsets.UTF_8));
        }
        assertThat(files(directory)).containsExactly(id.toString());
    }

    @Test
    @DisplayName("При конкурентной публикации одного UUID выигрывает только один файл")
    void rejectsConcurrentOverwrite() throws Exception {
        var storage = new LocalFileStorage(directory, 1024);
        var otherStorage = new LocalFileStorage(directory, 1024);
        var id = UUID.randomUUID();
        var start = new CountDownLatch(1);
        try (var first = storage.stage(bytes("first"));
             var second = otherStorage.stage(bytes("second"));
             var executor = Executors.newFixedThreadPool(2)) {
            var firstResult = executor.submit(() -> publishAfterSignal(start, first, id));
            var secondResult = executor.submit(() -> publishAfterSignal(start, second, id));
            start.countDown();

            assertThat(firstResult.get(5, TimeUnit.SECONDS) ^ secondResult.get(5, TimeUnit.SECONDS)).isTrue();
        }

        try (var input = storage.open(id)) {
            assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8)).isIn("first", "second");
        }
        assertThat(files(directory)).containsExactly(id.toString());
    }

    @Test
    @DisplayName("Один временный файл нельзя опубликовать повторно под другим UUID")
    void commitsOnlyOnce() throws IOException {
        var storage = new LocalFileStorage(directory, 1024);
        var id = UUID.randomUUID();
        try (var staged = storage.stage(bytes("content"))) {
            staged.commit(id);
            assertThatIllegalStateException().isThrownBy(() -> staged.commit(UUID.randomUUID()));
        }

        assertThat(files(directory)).containsExactly(id.toString());
    }

    @Test
    @DisplayName("Удаление идемпотентно и не затрагивает другие артефакты")
    void deletesOnlyRequestedArtifact() throws IOException {
        var storage = new LocalFileStorage(directory, 1024);
        var firstId = UUID.randomUUID();
        var secondId = UUID.randomUUID();
        try (var first = storage.stage(bytes("first")); var second = storage.stage(bytes("second"))) {
            first.commit(firstId);
            second.commit(secondId);
        }

        storage.delete(firstId);
        storage.delete(firstId);

        assertFailure(Reason.NOT_FOUND, () -> storage.open(firstId));
        assertThat(files(directory)).containsExactly(secondId.toString());
    }

    @Test
    @DisplayName("Чтение и удаление неизвестного артефакта не создают каталог хранилища")
    void missingArtifactDoesNotCreateDirectory() {
        var root = directory.resolve("missing");
        var storage = new LocalFileStorage(root, 1024);
        var id = UUID.randomUUID();

        assertFailure(Reason.NOT_FOUND, () -> storage.open(id));
        storage.delete(id);

        assertThat(root).doesNotExist();
    }

    @Test
    @DisplayName("Символьная ссылка под UUID не позволяет прочитать или удалить внешний файл")
    void rejectsArtifactSymlink() throws IOException {
        var root = Files.createDirectory(directory.resolve("artifacts"));
        var external = Files.writeString(directory.resolve("external.txt"), "secret");
        var id = UUID.randomUUID();
        var link = Files.createSymbolicLink(root.resolve(id.toString()), external);
        var storage = new LocalFileStorage(root, 1024);

        assertFailure(Reason.IO_ERROR, () -> storage.open(id));
        assertFailure(Reason.IO_ERROR, () -> storage.delete(id));
        try (var staged = storage.stage(bytes("replacement"))) {
            assertFailure(Reason.ALREADY_EXISTS, () -> staged.commit(id));
        }

        assertThat(Files.isSymbolicLink(link)).isTrue();
        assertThat(Files.readString(external)).isEqualTo("secret");
    }

    @Test
    @DisplayName("Каталог вместо файла не читается и не удаляется")
    void rejectsDirectoryAtArtifactPath() throws IOException {
        var id = UUID.randomUUID();
        var unexpected = Files.createDirectory(directory.resolve(id.toString()));
        var storage = new LocalFileStorage(directory, 1024);

        assertFailure(Reason.IO_ERROR, () -> storage.open(id));
        assertFailure(Reason.IO_ERROR, () -> storage.delete(id));
        assertThat(unexpected).isDirectory();
    }

    @Test
    @DisplayName("Корень хранилища не может быть символьной ссылкой")
    void rejectsSymlinkRoot() throws IOException {
        var real = Files.createDirectory(directory.resolve("real"));
        var link = Files.createSymbolicLink(directory.resolve("link"), real);
        var storage = new LocalFileStorage(link, 1024);

        assertFailure(Reason.IO_ERROR, () -> storage.stage(bytes("content")));
        assertFailure(Reason.IO_ERROR, () -> storage.open(UUID.randomUUID()));
        assertThat(files(real)).isEmpty();
    }

    @Test
    @DisplayName("Файл вместо корневого каталога даёт понятную ошибку ввода-вывода")
    void rejectsFileAsRoot() throws IOException {
        var root = Files.writeString(directory.resolve("not-a-directory"), "original");
        var storage = new LocalFileStorage(root, 1024);

        assertFailure(Reason.IO_ERROR, () -> storage.stage(bytes("content")));
        assertThat(Files.readString(root)).isEqualTo("original");
    }

    @Test
    @DisplayName("Неположительный лимит запрещён и при прямом создании хранилища")
    void requiresPositiveLimit() {
        assertThatIllegalArgumentException().isThrownBy(() -> new LocalFileStorage(directory, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new LocalFileStorage(directory, -1));
    }

    @Test
    @DisplayName("При прямом создании хранилища пустой путь тоже запрещён")
    void requiresNonblankRoot() {
        assertThatIllegalArgumentException().isThrownBy(() -> new LocalFileStorage(Path.of(""), 1024));
    }

    private static boolean publishAfterSignal(CountDownLatch start, StagedFile staged, UUID id)
            throws InterruptedException {
        start.await();
        try {
            staged.commit(id);
            return true;
        } catch (FileStorageException exception) {
            assertThat(exception.getReason()).isEqualTo(Reason.ALREADY_EXISTS);
            return false;
        }
    }

    private static ByteArrayInputStream bytes(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> files(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            return files.map(path -> path.getFileName().toString()).toList();
        }
    }

    private static void assertFailure(Reason reason, ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(FileStorageException.class, exception ->
                assertThat(exception.getReason()).isEqualTo(reason));
    }
}
