package ru.hse.vyshbuild.gateway.client;

import java.io.InputStream;
import java.util.UUID;
import java.util.function.Function;
import ru.hse.vyshbuild.contracts.artifact.ArtifactResponse;

public interface StoreClient extends AutoCloseable {
    // Входной поток upload.content() закрывает вызывающий код.
    ArtifactResponse upload(ArtifactUpload upload);

    ArtifactResponse metadata(UUID artifactId);

    // Поток действителен только внутри callback; закрытие выполняет клиент.
    <T> T withContent(UUID artifactId, Function<InputStream, T> action);

    @Override
    void close();
}
