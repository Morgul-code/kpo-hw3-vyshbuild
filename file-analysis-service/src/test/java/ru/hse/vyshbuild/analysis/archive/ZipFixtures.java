package ru.hse.vyshbuild.analysis.archive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class ZipFixtures {
    record Member(String name, byte[] content) {
    }

    private ZipFixtures() {
    }

    static Member text(String name, String content) {
        return new Member(name, content.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] zip(Member... members) throws IOException {
        return zip(false, StandardCharsets.UTF_8, "", members);
    }

    static byte[] zip(boolean stored, Charset charset, String comment, Member... members) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, charset)) {
            zip.setComment(comment);
            for (var member : members) {
                var entry = new ZipEntry(member.name());
                if (stored) {
                    var crc = new CRC32();
                    crc.update(member.content());
                    entry.setMethod(ZipEntry.STORED);
                    entry.setSize(member.content().length);
                    entry.setCompressedSize(member.content().length);
                    entry.setCrc(crc.getValue());
                }
                zip.putNextEntry(entry);
                zip.write(member.content());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    static List<Integer> centralHeaders(byte[] bytes) {
        int end = end(bytes);
        int position = (int) u32(bytes, end + 16);
        var result = new ArrayList<Integer>();
        while (position < end) {
            result.add(position);
            position += 46 + u16(bytes, position + 28) + u16(bytes, position + 30) + u16(bytes, position + 32);
        }
        return result;
    }

    static int end(byte[] bytes) {
        for (int i = bytes.length - 22; i >= 0; i--) {
            if (u32(bytes, i) == 0x06054b50L && i + 22 + u16(bytes, i + 20) == bytes.length) {
                return i;
            }
        }
        throw new IllegalArgumentException("Fixture has no ZIP end record");
    }

    static int local(byte[] bytes, int central) {
        return (int) u32(bytes, central + 42);
    }

    static int data(byte[] bytes, int central) {
        int local = local(bytes, central);
        return local + 30 + u16(bytes, local + 26) + u16(bytes, local + 28);
    }

    static void rename(byte[] bytes, int central, String name) {
        var encoded = name.getBytes(StandardCharsets.UTF_8);
        if (encoded.length != u16(bytes, central + 28)) {
            throw new IllegalArgumentException("Fixture rename must preserve byte length");
        }
        System.arraycopy(encoded, 0, bytes, central + 46, encoded.length);
        System.arraycopy(encoded, 0, bytes, local(bytes, central) + 30, encoded.length);
    }

    static void unixMode(byte[] bytes, int central, int mode) {
        bytes[central + 5] = 3;
        put32(bytes, central + 38, (long) mode << 16);
    }

    static void understateExpandedSizes(byte[] bytes) {
        for (var central : centralHeaders(bytes)) {
            understateExpandedSize(bytes, central);
        }
    }

    static void understateExpandedSize(byte[] bytes, int central) {
        int local = local(bytes, central);
        if ((u16(bytes, central + 8) & 8) != 0) {
            int descriptor = data(bytes, central) + (int) u32(bytes, central + 20);
            if (u32(bytes, descriptor) != 0x08074b50L) {
                throw new IllegalArgumentException("Fixture expects signed descriptors");
            }
            put32(bytes, descriptor + 12, 0);
        } else {
            put32(bytes, local + 22, 0);
        }
        put32(bytes, central + 24, 0);
    }

    static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    static long u32(byte[] bytes, int offset) {
        return Integer.toUnsignedLong(u16(bytes, offset) | (u16(bytes, offset + 2) << 16));
    }

    static void put16(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) value;
        bytes[offset + 1] = (byte) (value >>> 8);
    }

    static void put32(byte[] bytes, int offset, long value) {
        put16(bytes, offset, (int) value);
        put16(bytes, offset + 2, (int) (value >>> 16));
    }
}
