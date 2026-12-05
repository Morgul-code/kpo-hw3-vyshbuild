package ru.hse.vyshbuild.store.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.UUID;

import static ru.hse.vyshbuild.store.storage.FileStorageException.Reason;

public class LocalFileStorage implements FileStorage {
    private final Path root;
    private final long maxFileSize;

    public LocalFileStorage(Path root, long maxFileSize) {
        Objects.requireNonNull(root, "root");
        if (root.toString().isBlank()) {
            throw new IllegalArgumentException("Storage root must not be blank");
        }
        this.root = root.toAbsolutePath().normalize();
        if (maxFileSize <= 0) {
            throw new IllegalArgumentException("Maximum file size must be positive");
        }
        this.maxFileSize = maxFileSize;
    }

    @Override
    public StagedFile stage(InputStream content) {
        Objects.requireNonNull(content, "content");
        Path temporaryFile = null;
        try {
            temporaryFile = Files.createTempFile(directory(true), ".upload-", ".tmp");
            long size = 0;
            try (var output = Files.newOutputStream(
                    temporaryFile, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS
            )) {
                var buffer = new byte[8192];
                int count;
                while ((count = content.read(buffer)) != -1) {
                    if (count > maxFileSize - size) {
                        throw new FileStorageException(Reason.TOO_LARGE, "File exceeds the configured size limit");
                    }
                    output.write(buffer, 0, count);
                    size += count;
                }
            }
            return new LocalStagedFile(temporaryFile, size);
        } catch (IOException exception) {
            var failure = new FileStorageException(Reason.IO_ERROR, "Could not stage file", exception);
            cleanup(temporaryFile, failure);
            throw failure;
        } catch (RuntimeException exception) {
            cleanup(temporaryFile, exception);
            throw exception;
        }
    }

    @Override
    public InputStream open(UUID artifactId) {
        Objects.requireNonNull(artifactId, "artifactId");
        try {
            var file = directory(false).resolve(artifactId.toString());
            requireRegularFile(file);
            return Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException exception) {
            throw new FileStorageException(Reason.NOT_FOUND, "Artifact file not found", exception);
        } catch (IOException exception) {
            throw new FileStorageException(Reason.IO_ERROR, "Could not open artifact file", exception);
        }
    }

    @Override
    public void delete(UUID artifactId) {
        Objects.requireNonNull(artifactId, "artifactId");
        try {
            var file = directory(false).resolve(artifactId.toString());
            requireRegularFile(file);
            Files.delete(file);
        } catch (NoSuchFileException ignored) {
            // Повторная компенсация безопасна: отсутствие файла уже является нужным результатом.
        } catch (IOException exception) {
            throw new FileStorageException(Reason.IO_ERROR, "Could not delete artifact file", exception);
        }
    }

    private Path directory(boolean create) throws IOException {
        if (create) {
            Files.createDirectories(root);
        }
        var attributes = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory()) {
            throw new IOException("Storage root must be a directory, not a file or symbolic link");
        }
        return root.toRealPath();
    }

    private static void requireRegularFile(Path file) throws IOException {
        var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            throw new IOException("Artifact must be a regular file, not a directory or symbolic link");
        }
    }

    private static void cleanup(Path temporaryFile, RuntimeException failure) {
        if (temporaryFile == null) {
            return;
        }
        try {
            Files.deleteIfExists(temporaryFile);
        } catch (IOException exception) {
            failure.addSuppressed(exception);
        }
    }

    private final class LocalStagedFile implements StagedFile {
        private final Path temporaryFile;
        private final long size;
        private boolean committed;
        private boolean closed;

        private LocalStagedFile(Path temporaryFile, long size) {
            this.temporaryFile = temporaryFile;
            this.size = size;
        }

        @Override
        public long size() {
            return size;
        }

        @Override
        public synchronized void commit(UUID artifactId) {
            Objects.requireNonNull(artifactId, "artifactId");
            if (closed || committed) {
                throw new IllegalStateException("Staged file is already closed or committed");
            }
            try {
                var currentDirectory = directory(false);
                if (!currentDirectory.equals(temporaryFile.getParent())) {
                    throw new IOException("Storage directory changed during upload");
                }
                requireRegularFile(temporaryFile);
                var target = currentDirectory.resolve(artifactId.toString());

                // Hard link публикует готовые байты за одну операцию и не заменяет существующий путь.
                // ATOMIC_MOVE для этой задачи не подходит: на некоторых ОС он перезаписывает цель.
                Files.createLink(target, temporaryFile);
                try {
                    Files.delete(temporaryFile);
                } catch (IOException cleanupFailure) {
                    try {
                        Files.delete(target);
                    } catch (IOException rollbackFailure) {
                        cleanupFailure.addSuppressed(rollbackFailure);
                    }
                    throw cleanupFailure;
                }
                committed = true;
            } catch (FileAlreadyExistsException exception) {
                throw new FileStorageException(Reason.ALREADY_EXISTS, "Artifact file already exists", exception);
            } catch (IOException | UnsupportedOperationException exception) {
                throw new FileStorageException(Reason.IO_ERROR, "Could not publish artifact file", exception);
            }
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            try {
                Files.deleteIfExists(temporaryFile);
                closed = true;
            } catch (IOException exception) {
                throw new FileStorageException(Reason.IO_ERROR, "Could not remove temporary file", exception);
            }
        }
    }
}
