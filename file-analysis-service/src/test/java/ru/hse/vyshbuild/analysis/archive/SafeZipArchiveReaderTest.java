package ru.hse.vyshbuild.analysis.archive;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.unit.DataSize;
import ru.hse.vyshbuild.analysis.config.ArchiveLimits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.hse.vyshbuild.analysis.archive.ArchiveException.Reason;
import static ru.hse.vyshbuild.analysis.archive.ZipFixtures.*;

class SafeZipArchiveReaderTest {
    @TempDir
    private Path directory;

    @AfterEach
    void temporaryArchiveIsCleanedUp() throws IOException {
        var spool = directory.resolve("spool");
        if (Files.isDirectory(spool)) {
            try (var files = Files.list(spool)) {
                assertThat(files.toList()).isEmpty();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("STORED и DEFLATED читаются с UTF-8 именами, каталогами и фактическими размерами")
    void readsValidArchive(boolean stored) throws IOException {
        var data = zip(stored, StandardCharsets.UTF_8, "comment PK\u0005\u0006 inside a ZIP comment",
                text("проект/", ""), text("проект/pom.xml", "<project/>"),
                text("проект/src/Main.java", "class Main {}"), text("проект/empty.txt", ""));

        var snapshot = inspect(data, limits());

        assertThat(snapshot.compressedSize()).isEqualTo(data.length);
        assertThat(snapshot.expandedSize()).isEqualTo("<project/>".length() + "class Main {}".length());
        assertThat(snapshot.entries()).extracting(ArchiveEntryInfo::path)
                .containsExactly("проект", "проект/pom.xml", "проект/src/Main.java", "проект/empty.txt");
        assertThat(snapshot.entries().getFirst().directory()).isTrue();
        assertThat(snapshot.entries().get(1).size()).isEqualTo("<project/>".length());
        assertThatThrownBy(() -> snapshot.entries().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(directory.resolve("проект")).doesNotExist();
    }

    @Test
    @DisplayName("Пустой ZIP читается, а пригодность пустого проекта решат правила анализа")
    void readsEmptyZip() throws IOException {
        var snapshot = inspect(zip(), limits());

        assertThat(snapshot.entries()).isEmpty();
        assertThat(snapshot.expandedSize()).isZero();
    }

    @Test
    @DisplayName("Имена в стандартной старой кодировке ZIP CP437 тоже поддерживаются")
    void readsLegacyEncoding() throws IOException {
        var snapshot = inspect(zip(false, Charset.forName("IBM437"), "", text("café/Main.java", "class Main {}")), limits());

        assertThat(snapshot.entries().getFirst().path()).isEqualTo("café/Main.java");
    }

    @Test
    @DisplayName("Вложенный ZIP не распаковывается рекурсивно")
    void doesNotInspectNestedArchives() throws IOException {
        var snapshot = inspect(zip(new Member("nested.zip", new byte[]{1, 2, 3})), limits());

        assertThat(snapshot.entries()).containsExactly(new ArchiveEntryInfo("nested.zip", 3, false));
    }

    @ParameterizedTest
    @ValueSource(strings = {"../escape.txt", "/tmp/escape.txt", "C:\\escape.txt", "a\\b", "src/../Main.java"})
    @DisplayName("Zip Slip и обратные слеши отклоняются, внешний файл не затрагивается")
    void rejectsUnsafePaths(String path) throws IOException {
        var external = Files.writeString(directory.resolve("escape.txt"), "original");

        assertRejected(zip(text(path, "replacement")), limits(), Reason.UNSAFE_PATH);

        assertThat(Files.readString(external)).isEqualTo("original");
    }

    @Test
    @DisplayName("Одинаковые и Unicode-эквивалентные пути не могут скрывать разные записи")
    void rejectsDuplicatePaths() throws IOException {
        var exact = zip(text("one.txt", "one"), text("two.txt", "two"));
        rename(exact, centralHeaders(exact).get(1), "one.txt");
        assertRejected(exact, limits(), Reason.UNSAFE_PATH);
        assertRejected(zip(text("é.txt", "one"), text("e\u0301.txt", "two")), limits(), Reason.UNSAFE_PATH);
        assertRejected(zip(text("a", "file"), text("a/", "")), limits(), Reason.UNSAFE_PATH);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @DisplayName("Файл не может одновременно быть родителем других записей при любом порядке")
    void rejectsFileDirectoryConflicts(boolean parentFirst) throws IOException {
        var parent = text("src", "not a directory");
        var child = text("src/Main.java", "class Main {}");

        assertRejected(parentFirst ? zip(parent, child) : zip(child, parent), limits(), Reason.UNSAFE_PATH);
    }

    @ParameterizedTest
    @ValueSource(ints = {0120777, 0010644, 0060644})
    @DisplayName("Символьные ссылки, FIFO и устройства Unix отклоняются")
    void rejectsSpecialUnixEntries(int mode) throws IOException {
        var data = zip(text("entry", "target"));
        unixMode(data, centralHeaders(data).getFirst(), mode);

        assertRejected(data, limits(), Reason.UNSUPPORTED_ENTRY);
    }

    @Test
    @DisplayName("Обычный Unix-файл разрешён, каталог с содержимым запрещён")
    void handlesDirectoryAndUnixMetadata() throws IOException {
        var regular = zip(text("Main.java", "class Main {}"));
        unixMode(regular, centralHeaders(regular).getFirst(), 0100644);
        assertThat(inspect(regular, limits()).entries()).hasSize(1);
        assertRejected(zip(text("directory/", "hidden data")), limits(), Reason.INVALID_ZIP);
    }

    @Test
    @DisplayName("Шифрование и неподдерживаемые методы сжатия не запускают декодер")
    void rejectsUnsupportedFeatures() throws IOException {
        var encrypted = zip(text("work.txt", "content"));
        int central = centralHeaders(encrypted).getFirst();
        int flags = u16(encrypted, central + 8) | 1;
        put16(encrypted, central + 8, flags);
        put16(encrypted, local(encrypted, central) + 6, flags);
        assertRejected(encrypted, limits(), Reason.UNSUPPORTED_ENTRY);

        var method = zip(text("work.txt", "content"));
        central = centralHeaders(method).getFirst();
        put16(method, central + 10, 12);
        put16(method, local(method, central) + 8, 12);
        assertRejected(method, limits(), Reason.UNSUPPORTED_ENTRY);
    }

    @Test
    @DisplayName("Многодисковый ZIP и признаки ZIP64 отклоняются явно")
    void rejectsMultiDiskAndZip64() throws IOException {
        var split = zip(text("work.txt", "content"));
        put16(split, end(split) + 4, 1);
        assertRejected(split, limits(), Reason.UNSUPPORTED_ENTRY);

        var zip64 = zip(text("work.txt", "content"));
        put16(zip64, end(zip64) + 10, 0xffff);
        assertRejected(zip64, limits(), Reason.UNSUPPORTED_ENTRY);
    }

    @Test
    @DisplayName("Лимиты сжатого архива, файла, суммы и количества записей действительно применяются")
    void enforcesLimits() throws IOException {
        var data = zip(text("a", "123456"));
        assertRejected(data, limits(data.length - 1, 100, 100, 10), Reason.LIMIT_EXCEEDED);
        assertRejected(data, limits(10000, 5, 100, 10), Reason.LIMIT_EXCEEDED);
        assertRejected(zip(text("a", "123"), text("b", "456")), limits(10000, 10, 5, 10), Reason.LIMIT_EXCEEDED);
        assertRejected(zip(text("a", ""), text("b", "")), limits(10000, 10, 10, 1), Reason.LIMIT_EXCEEDED);
        assertThat(inspect(data, limits(data.length, 6, 6, 1)).expandedSize()).isEqualTo(6);
    }

    @Test
    @DisplayName("Заниженные размеры в заголовках не обходят фактический лимит распаковки")
    void countsActualExpandedBytes() throws IOException {
        var data = zip(text("a", "0123456789"));
        understateExpandedSizes(data);
        assertRejected(data, limits(10000, 8, 100, 10), Reason.LIMIT_EXCEEDED);

        data = zip(text("a", "123456"), text("b", "789012"));
        understateExpandedSize(data, centralHeaders(data).get(1));
        assertRejected(data, limits(10000, 100, 10, 10), Reason.LIMIT_EXCEEDED);
    }

    @Test
    @DisplayName("Высокая степень сжатия не позволяет ZIP-бомбе превысить лимит")
    void rejectsHighlyCompressedBomb() throws IOException {
        var data = zip(new Member("zeros.bin", new byte[100_000]));
        assertThat(data.length).isLessThan(1000);
        understateExpandedSizes(data);

        assertRejected(data, limits(10000, 1024, 2048, 10), Reason.LIMIT_EXCEEDED);
    }

    @Test
    @DisplayName("Ложное число записей в EOCD не обходит предварительную проверку центрального каталога")
    void boundsDirectoryBeforeLibraryParsing() throws IOException {
        var data = zip(text("a", ""), text("b", ""));
        int end = end(data);
        put16(data, end + 8, 1);
        put16(data, end + 10, 1);

        assertRejected(data, limits(10000, 100, 100, 1), Reason.LIMIT_EXCEEDED);
        assertRejected(data, limits(), Reason.INVALID_ZIP);
    }

    @Test
    @DisplayName("Пустой поток, не-ZIP, усечённый файл и хвостовой мусор не принимаются как ZIP")
    void rejectsInvalidContainers() throws IOException {
        assertRejected(new byte[0], limits(), Reason.INVALID_ZIP);
        assertRejected("this is not an archive, only text".getBytes(StandardCharsets.UTF_8), limits(), Reason.INVALID_ZIP);
        var data = zip(text("a", "content"));
        assertRejected(Arrays.copyOf(data, data.length - 10), limits(), Reason.INVALID_ZIP);
        assertRejected(Arrays.copyOf(data, data.length + 5), limits(), Reason.INVALID_ZIP);
    }

    @Test
    @DisplayName("CRC проверяется по распакованным байтам, а не только по заголовкам")
    void detectsCorruptedPayload() throws IOException {
        var data = zip(true, StandardCharsets.UTF_8, "", text("a", "content"));
        data[data(data, centralHeaders(data).getFirst())] ^= 1;

        assertRejected(data, limits(), Reason.INVALID_ZIP);
    }

    @Test
    @DisplayName("Несовпадение локального имени, дескриптора или смещения каталога считается повреждением")
    void detectsInconsistentHeaders() throws IOException {
        var name = zip(text("a", "content"));
        name[30] = 'b';
        assertRejected(name, limits(), Reason.INVALID_ZIP);

        var descriptor = zip(text("a", "content"));
        int central = centralHeaders(descriptor).getFirst();
        int position = data(descriptor, central) + (int) u32(descriptor, central + 20);
        descriptor[position + 4] ^= 1;
        assertRejected(descriptor, limits(), Reason.INVALID_ZIP);

        var offset = zip(text("a", "content"));
        put32(offset, end(offset) + 16, 0xffffffffL - 1);
        assertRejected(offset, limits(), Reason.INVALID_ZIP);
    }

    @Test
    @DisplayName("Перекрывающиеся записи отвергаются до распаковки")
    void rejectsOverlappingEntries() throws IOException {
        var data = zip(text("a", "same"), text("b", "same"));
        var headers = centralHeaders(data);
        int second = headers.get(1);
        data[second + 46] = 'a';
        put32(data, second + 42, local(data, headers.getFirst()));

        assertRejected(data, limits(), Reason.INVALID_ZIP);
    }

    @Test
    @DisplayName("Повреждённая UTF-8 кодировка имени не маскируется заменой символов")
    void rejectsBrokenFilenameEncoding() throws IOException {
        var data = zip(text("a.txt", "content"));
        int central = centralHeaders(data).getFirst();
        data[central + 46] = (byte) 0xc3;
        data[local(data, central) + 30] = (byte) 0xc3;

        assertRejected(data, limits(), Reason.INVALID_ZIP);
    }

    @Test
    @DisplayName("Reader не закрывает входной поток, принадлежащий вызывающему коду")
    void preservesInputOwnership() throws IOException {
        var source = new ByteArrayInputStream(zip(text("a", "content"))) {
            private boolean closed;

            @Override
            public void close() {
                closed = true;
            }
        };

        new SafeZipArchiveReader(limits()).inspect(source);

        assertThat(source.closed).isFalse();
    }

    @Test
    @DisplayName("Сбой чтения источника отличается от ошибки пользовательского ZIP и очищает временные данные")
    void preservesInputFailure() {
        var source = new InputStream() {
            private int count;

            @Override
            public int read() throws IOException {
                if (count++ == 0) {
                    return 'P';
                }
                throw new IOException("source failed");
            }
        };

        assertThatThrownBy(() -> new SafeZipArchiveReader(limits()).inspect(source))
                .isInstanceOf(ArchiveReadException.class)
                .hasCauseInstanceOf(IOException.class);
    }

    @Test
    @DisplayName("Ошибка временного каталога является технической и не повреждает существующий файл")
    void preservesTemporaryStorageFailure() throws IOException {
        var spool = Files.writeString(directory.resolve("spool"), "original");

        assertThatThrownBy(() -> inspect(zip(text("a", "content")), limits()))
                .isInstanceOf(ArchiveReadException.class)
                .hasCauseInstanceOf(IOException.class);
        assertThat(Files.readString(spool)).isEqualTo("original");
    }

    private ArchiveLimits limits() {
        return limits(1024 * 1024, 128 * 1024, 256 * 1024, 100);
    }

    private ArchiveLimits limits(long archive, long entry, long expanded, int entries) {
        return new ArchiveLimits(directory.resolve("spool"), DataSize.ofBytes(archive), DataSize.ofBytes(entry),
                DataSize.ofBytes(expanded), entries, 512, 32);
    }

    private static ArchiveSnapshot inspect(byte[] data, ArchiveLimits limits) {
        return new SafeZipArchiveReader(limits).inspect(new ByteArrayInputStream(data));
    }

    private static void assertRejected(byte[] data, ArchiveLimits limits, Reason reason) {
        assertThatThrownBy(() -> inspect(data, limits))
                .isInstanceOfSatisfying(ArchiveException.class, exception ->
                        assertThat(exception.getReason()).isEqualTo(reason));
    }
}
