package ru.hse.vyshbuild.analysis.archive;

import java.io.InputStream;

public interface ArchiveReader {
    // Поток принадлежит вызывающему коду; распакованные файлы на диск не записываются.
    ArchiveSnapshot inspect(InputStream source);
}
