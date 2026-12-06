package ru.hse.vyshbuild.analysis.archive;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.TreeMap;
import ru.hse.vyshbuild.analysis.config.ArchiveLimits;

import static ru.hse.vyshbuild.analysis.archive.ArchiveException.Reason;

// Ограничивает центральный каталог ДО того, как ZIP-библиотека создаст объекты всех записей.
final class ZipDirectoryGuard {
    private ZipDirectoryGuard() {
    }

    static int inspect(Path path, long size, ArchiveLimits limits) throws IOException {
        if (size < 22) {
            throw invalid();
        }
        try (var file = new RandomAccessFile(path.toFile(), "rw")) {
            var tail = new byte[(int) Math.min(size, 22 + 65535)];
            file.seek(size - tail.length);
            file.readFully(tail);
            int end = -1;
            for (int i = tail.length - 22; i >= 0; i--) {
                if (u32(tail, i) == 0x06054b50L && i + 22 + u16(tail, i + 20) == tail.length) {
                    end = i;
                    break;
                }
            }
            if (end < 0) {
                throw invalid();
            }
            if (u16(tail, end + 4) != 0 || u16(tail, end + 6) != 0) {
                throw unsupported();
            }
            int expected = u16(tail, end + 10);
            long centralSize = u32(tail, end + 12);
            long centralStart = u32(tail, end + 16);
            if (expected == 0xffff || centralSize == 0xffffffffL || centralStart == 0xffffffffL) {
                throw unsupported();
            }
            if (u16(tail, end + 8) != expected) {
                throw invalid();
            }
            if (expected > limits.maxEntries()) {
                throw limit();
            }
            long centralEnd = size - tail.length + end;
            if (centralStart + centralSize != centralEnd || (expected == 0 && centralEnd != 0)) {
                throw invalid();
            }
            int count = 0;
            long declaredSize = 0;
            long cursor = centralStart;
            var ranges = new TreeMap<Long, Long>();
            while (cursor < centralEnd) {
                if (count >= limits.maxEntries()) {
                    throw limit();
                }
                if (centralEnd - cursor < 46) {
                    throw invalid();
                }
                var header = new byte[46];
                file.seek(cursor);
                file.readFully(header);
                if (u32(header, 0) != 0x02014b50L) {
                    throw invalid();
                }
                int nameLength = u16(header, 28);
                if (nameLength == 0) {
                    throw invalid();
                }
                if (nameLength > 4L * limits.maxPathLength()) {
                    throw limit();
                }
                long next = cursor + 46 + nameLength + u16(header, 30) + u16(header, 32);
                if (next > centralEnd) {
                    throw invalid();
                }
                long compressed = u32(header, 20);
                long expanded = u32(header, 24);
                long local = u32(header, 42);
                if (u16(header, 34) != 0 || compressed == 0xffffffffL
                        || expanded == 0xffffffffL || local == 0xffffffffL) {
                    throw unsupported();
                }
                if (expanded > limits.maxEntrySize().toBytes()
                        || expanded > limits.maxExpandedSize().toBytes() - declaredSize) {
                    throw limit();
                }
                declaredSize += expanded;
                var rawName = new byte[nameLength];
                file.readFully(rawName);
                long dataEnd = validateLocal(file, local, centralStart, header, rawName);
                var before = ranges.floorEntry(local);
                var after = ranges.ceilingEntry(local);
                if ((before != null && before.getValue() > local) || (after != null && after.getKey() < dataEnd)) {
                    throw invalid();
                }
                ranges.put(local, dataEnd);
                cursor = next;
                count++;
            }
            if (cursor != centralEnd || count != expected) {
                throw invalid();
            }
            // Сигнатура EOCD внутри комментария не должна сбивать повторный поиск в ZIP-библиотеке.
            // Меняем только нашу временную копию; позиции данных и центрального каталога прежние.
            file.seek(centralEnd + 20);
            file.writeShort(0);
            file.setLength(centralEnd + 22);
            return count;
        }
    }

    private static long validateLocal(
            RandomAccessFile file, long offset, long centralStart, byte[] central, byte[] rawName
    ) throws IOException {
        if (offset > centralStart - 30) {
            throw invalid();
        }
        var local = new byte[30];
        file.seek(offset);
        file.readFully(local);
        if (u32(local, 0) != 0x04034b50L || u16(local, 6) != u16(central, 8)
                || u16(local, 8) != u16(central, 10) || u16(local, 26) != rawName.length) {
            throw invalid();
        }
        if (u32(local, 18) == 0xffffffffL || u32(local, 22) == 0xffffffffL) {
            throw unsupported();
        }
        long dataStart = offset + 30 + rawName.length + u16(local, 28);
        long dataEnd = dataStart + u32(central, 20);
        if (dataEnd > centralStart) {
            throw invalid();
        }
        var localName = new byte[rawName.length];
        file.readFully(localName);
        if (!Arrays.equals(rawName, localName)) {
            throw invalid();
        }
        if ((u16(local, 6) & 8) == 0) {
            if (u32(local, 14) != u32(central, 16) || u32(local, 18) != u32(central, 20)
                    || u32(local, 22) != u32(central, 24)) {
                throw invalid();
            }
        } else {
            if (centralStart - dataEnd < 12) {
                throw invalid();
            }
            var descriptor = new byte[(int) Math.min(16, centralStart - dataEnd)];
            file.seek(dataEnd);
            file.readFully(descriptor);
            if (descriptor.length == 16 && u32(descriptor, 0) == 0x08074b50L
                    && matchesDescriptor(descriptor, 4, central)) {
                dataEnd += 16;
            } else if (matchesDescriptor(descriptor, 0, central)) {
                dataEnd += 12;
            } else {
                throw invalid();
            }
        }
        return dataEnd;
    }

    private static boolean matchesDescriptor(byte[] descriptor, int offset, byte[] central) {
        return u32(descriptor, offset) == u32(central, 16)
                && u32(descriptor, offset + 4) == u32(central, 20)
                && u32(descriptor, offset + 8) == u32(central, 24);
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    private static long u32(byte[] bytes, int offset) {
        return Integer.toUnsignedLong(u16(bytes, offset) | (u16(bytes, offset + 2) << 16));
    }

    private static ArchiveException invalid() {
        return new ArchiveException(Reason.INVALID_ZIP, "ZIP directory or local headers are inconsistent");
    }

    private static ArchiveException unsupported() {
        return new ArchiveException(Reason.UNSUPPORTED_ENTRY, "Multi-disk ZIP and ZIP64 are not supported");
    }

    private static ArchiveException limit() {
        return new ArchiveException(Reason.LIMIT_EXCEEDED, "ZIP metadata exceeds configured limits");
    }
}
