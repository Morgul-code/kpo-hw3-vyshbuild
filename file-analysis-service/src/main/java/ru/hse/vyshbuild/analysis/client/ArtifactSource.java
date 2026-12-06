package ru.hse.vyshbuild.analysis.client;

import java.io.InputStream;
import java.util.UUID;
import java.util.function.Function;

public interface ArtifactSource {
    // Поток действителен только внутри callback; соединение и поток закрывает реализация.
    <T> T withContent(UUID artifactId, Function<InputStream, T> action);
}
