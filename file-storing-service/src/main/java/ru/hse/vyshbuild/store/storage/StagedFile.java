package ru.hse.vyshbuild.store.storage;

import java.util.UUID;

public interface StagedFile extends AutoCloseable {
    long size();

    void commit(UUID artifactId);

    @Override
    void close();
}
