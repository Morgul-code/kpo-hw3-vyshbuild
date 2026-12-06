package ru.hse.vyshbuild.analysis.archive;

import java.text.Normalizer;
import ru.hse.vyshbuild.analysis.config.ArchiveLimits;

import static ru.hse.vyshbuild.analysis.archive.ArchiveException.Reason;

final class ArchivePaths {
    private ArchivePaths() {
    }

    static String canonicalize(String name, boolean directory, ArchiveLimits limits) {
        if (name == null || name.isBlank() || name.startsWith("/")
                || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new ArchiveException(Reason.UNSAFE_PATH, "Archive contains an unsafe path");
        }
        if (name.length() > limits.maxPathLength()) {
            throw new ArchiveException(Reason.LIMIT_EXCEEDED, "Archive path is too long");
        }
        var path = Normalizer.normalize(name, Normalizer.Form.NFC);
        if (path.length() > limits.maxPathLength()) {
            throw new ArchiveException(Reason.LIMIT_EXCEEDED, "Normalized archive path is too long");
        }
        if (directory && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        var segments = path.split("/", -1);
        for (var segment : segments) {
            if (segment.isBlank() || segment.equals(".") || segment.equals("..")) {
                throw new ArchiveException(Reason.UNSAFE_PATH, "Archive contains an ambiguous or traversing path");
            }
        }
        if (segments.length > limits.maxPathDepth()) {
            throw new ArchiveException(Reason.LIMIT_EXCEEDED, "Archive path nesting is too deep");
        }
        return path;
    }
}
