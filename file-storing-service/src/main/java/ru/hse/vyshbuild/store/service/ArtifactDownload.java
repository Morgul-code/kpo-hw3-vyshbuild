package ru.hse.vyshbuild.store.service;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;

public record ArtifactDownload(
        ArtifactResponse metadata,
        InputStream content
) implements AutoCloseable {
    public ArtifactDownload {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(content, "content");
    }

    @Override
    public void close() throws IOException {
        content.close();
    }
}
