package ru.hse.vyshbuild.analysis.archive;

import java.util.List;

public record ArchiveSnapshot(
        List<ArchiveEntryInfo> entries,
        long compressedSize,
        long expandedSize
) {
    public ArchiveSnapshot {
        entries = List.copyOf(entries);
        if (compressedSize < 0 || expandedSize < 0) {
            throw new IllegalArgumentException("Archive sizes must not be negative");
        }
    }
}
