package ru.hse.vyshbuild.analysis.archive;

import java.util.Objects;

public record ArchiveEntryInfo(
        String path,
        long size,
        boolean directory
) {
    public ArchiveEntryInfo {
        Objects.requireNonNull(path, "path");
        if (size < 0 || (directory && size != 0)) {
            throw new IllegalArgumentException("Invalid entry size");
        }
    }
}
