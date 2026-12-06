package ru.hse.vyshbuild.analysis.archive;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Objects;
import java.util.TreeMap;
import java.util.zip.CRC32;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import ru.hse.vyshbuild.analysis.config.ArchiveLimits;

import static ru.hse.vyshbuild.analysis.archive.ArchiveException.Reason;

public class SafeZipArchiveReader implements ArchiveReader {
    private static final Charset LEGACY_CHARSET = Charset.forName("IBM437");

    private final ArchiveLimits limits;

    public SafeZipArchiveReader(ArchiveLimits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    @Override
    public ArchiveSnapshot inspect(InputStream source) {
        Objects.requireNonNull(source, "source");
        try (var archive = spool(source)) {
            final int expectedEntries;
            try {
                expectedEntries = ZipDirectoryGuard.inspect(archive.path(), archive.size(), limits);
            } catch (IOException exception) {
                throw new ArchiveReadException("Could not read temporary ZIP", exception);
            }
            return inspectEntries(archive, expectedEntries);
        }
    }

    private ArchiveSnapshot inspectEntries(TemporaryArchive archive, int expectedEntries) {
        try (var zip = ZipFile.builder().setPath(archive.path()).setCharset(LEGACY_CHARSET).get()) {
            var entries = new ArrayList<ArchiveEntryInfo>();
            var paths = new TreeMap<String, Boolean>();
            var iterator = zip.getEntries();
            var buffer = new byte[8192];
            long total = 0;
            while (iterator.hasMoreElements()) {
                if (entries.size() >= limits.maxEntries()) {
                    throw new ArchiveException(Reason.LIMIT_EXCEEDED, "Too many ZIP entries");
                }
                var entry = iterator.nextElement();
                validateType(zip, entry);
                var path = ArchivePaths.canonicalize(entry.getName(), entry.isDirectory(), limits);
                // Проверяем и исходное имя, чтобы Unicode extra field не скрывал опасный путь.
                ArchivePaths.canonicalize(decodeRawName(entry), entry.isDirectory(), limits);
                addPath(paths, path, entry.isDirectory());
                if (entry.getSize() < 0 || entry.getCompressedSize() < 0 || entry.getCrc() < 0) {
                    throw new ArchiveException(Reason.INVALID_ZIP, "ZIP entry has incomplete metadata");
                }
                long size = 0;
                var crc = new CRC32();
                try (var content = zip.getInputStream(entry)) {
                    int count;
                    while ((count = content.read(buffer)) != -1) {
                        if (count > limits.maxEntrySize().toBytes() - size
                                || count > limits.maxExpandedSize().toBytes() - total) {
                            throw new ArchiveException(Reason.LIMIT_EXCEEDED, "Expanded ZIP exceeds configured limits");
                        }
                        size += count;
                        total += count;
                        crc.update(buffer, 0, count);
                    }
                }
                if (size != entry.getSize() || crc.getValue() != entry.getCrc() || (entry.isDirectory() && size != 0)) {
                    throw new ArchiveException(Reason.INVALID_ZIP, "ZIP entry size or CRC does not match its data");
                }
                entries.add(new ArchiveEntryInfo(path, size, entry.isDirectory()));
            }
            if (entries.size() != expectedEntries) {
                throw new ArchiveException(Reason.INVALID_ZIP, "ZIP directory entry count is inconsistent");
            }
            return new ArchiveSnapshot(entries, archive.size(), total);
        } catch (IOException exception) {
            throw new ArchiveException(Reason.INVALID_ZIP, "Could not decode ZIP data", exception);
        }
    }

    private static void validateType(ZipFile zip, ZipArchiveEntry entry) {
        int type = entry.getUnixMode() & 0170000;
        if (entry.isUnixSymlink() || (type != 0 && type != 0100000 && type != 0040000)
                || (type == 0040000 && !entry.isDirectory()) || (type == 0100000 && entry.isDirectory())
                || entry.getGeneralPurposeBit().usesEncryption()
                || (entry.getMethod() != 0 && entry.getMethod() != 8) || !zip.canReadEntryData(entry)) {
            throw new ArchiveException(Reason.UNSUPPORTED_ENTRY, "Encrypted or special ZIP entries are not supported");
        }
    }

    private static String decodeRawName(ZipArchiveEntry entry) {
        var charset = entry.getGeneralPurposeBit().usesUTF8ForNames()
                ? StandardCharsets.UTF_8 : LEGACY_CHARSET;
        try {
            return charset.newDecoder().decode(ByteBuffer.wrap(entry.getRawName())).toString();
        } catch (CharacterCodingException exception) {
            throw new ArchiveException(Reason.INVALID_ZIP, "ZIP filename encoding is invalid", exception);
        }
    }

    private static void addPath(TreeMap<String, Boolean> paths, String path, boolean directory) {
        if (paths.containsKey(path)) {
            throw new ArchiveException(Reason.UNSAFE_PATH, "ZIP contains duplicate paths");
        }
        for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
            if (Boolean.FALSE.equals(paths.get(path.substring(0, slash)))) {
                throw new ArchiveException(Reason.UNSAFE_PATH, "ZIP file is used as a parent directory");
            }
        }
        var child = paths.ceilingKey(path + "/");
        if (!directory && child != null && child.startsWith(path + "/")) {
            throw new ArchiveException(Reason.UNSAFE_PATH, "ZIP file conflicts with existing child paths");
        }
        paths.put(path, directory);
    }

    private TemporaryArchive spool(InputStream source) {
        Path temporary = null;
        try {
            Files.createDirectories(limits.tempDirectory());
            temporary = Files.createTempFile(limits.tempDirectory(), ".archive-", ".zip");
            long size = 0;
            try (var output = Files.newOutputStream(temporary)) {
                var buffer = new byte[8192];
                int count;
                while ((count = source.read(buffer)) != -1) {
                    if (count > limits.maxArchiveSize().toBytes() - size) {
                        throw new ArchiveException(Reason.LIMIT_EXCEEDED, "Compressed ZIP exceeds configured limit");
                    }
                    output.write(buffer, 0, count);
                    size += count;
                }
            }
            return new TemporaryArchive(temporary, size);
        } catch (IOException exception) {
            var failure = new ArchiveReadException("Could not copy ZIP input to temporary storage", exception);
            cleanup(temporary, failure);
            throw failure;
        } catch (RuntimeException exception) {
            cleanup(temporary, exception);
            throw exception;
        }
    }

    private static void cleanup(Path path, RuntimeException failure) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException exception) {
                failure.addSuppressed(exception);
            }
        }
    }

    private record TemporaryArchive(Path path, long size) implements AutoCloseable {
        @Override
        public void close() {
            try {
                Files.deleteIfExists(path);
            } catch (IOException exception) {
                throw new ArchiveReadException("Could not delete temporary ZIP", exception);
            }
        }
    }
}
