package ru.hse.vyshbuild.store.storage;

import java.io.InputStream;
import java.util.UUID;

public interface FileStorage {
    // Входной поток закрывает вызывающий код, а возвращённый StagedFile — через try-with-resources.
    StagedFile stage(InputStream content);

    // Возвращённый поток закрывает вызывающий код.
    InputStream open(UUID artifactId);

    // Нужен в том числе для компенсации, если сохранение метаданных не завершилось.
    void delete(UUID artifactId);
}
