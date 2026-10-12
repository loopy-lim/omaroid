package dev.loopy.desktop;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Separate bounded POSIX PAX path for the complete immutable Arch runtime. */
public final class ArchTarArchive {
    public static final long MAX_BYTES = 12L * 1024 * 1024 * 1024;
    public static final int MAX_ENTRIES = 300000;
    private static final int PAX_BYTES = 128 * 1024;
    private static final long MAX_PAX_TOTAL = 64L * 1024 * 1024;

    public static final class Result {
        public final int entries;
        public final long materializedBytes;
        Result(int entries, long bytes) { this.entries = entries; this.materializedBytes = bytes; }
    }

    public static Result extract(InputStream input, Path destination, long maxBytes, int maxEntries) throws IOException {
        if (maxBytes <= 0 || maxBytes > MAX_BYTES || maxEntries <= 0 || maxEntries > MAX_ENTRIES)
            throw new IllegalArgumentException("invalid Arch extraction limits");
        interrupted();
        if (Files.isSymbolicLink(destination)) throw new IOException("Arch destination is a symlink");
        Files.createDirectories(destination);
        Path root = destination.toRealPath();
        byte[] header = new byte[512], chunk = new byte[32768];
        Set<Path> claimed = new HashSet<>();
        List<Path[]> hardlinks = new ArrayList<>();
        Map<String, String> pax = null;
        int count = 0, extensions = 0;
        long total = 0, paxTotal = 0;
        while (true) {
            interrupted(); readExactly(input, header, 0, header.length);
            if (zero(header)) {
                if (pax != null) throw new IOException("orphaned PAX header");
                readExactly(input, header, 0, header.length);
                if (!zero(header)) throw new IOException("missing tar end marker");
                int got;
                while ((got = input.read(chunk)) != -1) {
                    interrupted();
                    for (int i = 0; i < got; i++) if (chunk[i] != 0) throw new IOException("data after tar end");
                }
                break;
            }
            checksum(header);
            char kind = (char)header[156];
            long size = octal(header, 124, 12);
            if (kind == 'x') {
                if (pax != null || size <= 0 || size > PAX_BYTES || ++extensions > maxEntries
                        || size > MAX_PAX_TOTAL - paxTotal) throw new IOException("invalid PAX metadata budget");
                paxTotal += size;
                byte[] data = new byte[(int)size]; readExactly(input, data, 0, data.length);
                pax = parsePax(data); discard(input, (512 - size % 512) % 512, chunk);
                continue;
            }
            if (kind != '0' && kind != 0 && kind != '5' && kind != '1' && kind != '2')
                throw new IOException("unsupported Arch archive type");
            if (++count > maxEntries || size < 0 || size > 2L * 1024 * 1024 * 1024)
                throw new IOException("Arch entry budget exceeded");
            String name = text(header, 0, 100), prefix = text(header, 345, 155);
            if (!prefix.isEmpty()) name = prefix + "/" + name;
            String link = text(header, 157, 100);
            if (pax != null) {
                if (pax.containsKey("path")) name = pax.get("path");
                if (pax.containsKey("linkpath")) link = pax.get("linkpath");
                pax = null;
            }
            Path path = path(root, name);
            if (!claimed.add(path)) throw new IOException("duplicate Arch archive path");
            if (kind == '5') {
                if (size != 0) throw new IOException("directory contains archive data");
                parents(root, path); Files.createDirectories(path);
            } else if (kind == '0' || kind == 0) {
                if (path.equals(root) || size > maxBytes - total) throw new IOException("Arch payload exceeds budget");
                parents(root, path.getParent()); Files.createDirectories(path.getParent());
                try (OutputStream output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
                    copy(input, output, size, chunk);
                }
                total += size;
                if ((octal(header, 100, 8) & 0100) != 0 && !path.toFile().setExecutable(true, true))
                    throw new IOException("cannot set Arch executable mode");
                discard(input, (512 - size % 512) % 512, chunk);
                continue;
            } else {
                if (size != 0 || path.equals(root) || link.isEmpty() || link.length() > 4096 || link.indexOf('\0') >= 0)
                    throw new IOException("invalid Arch link");
                parents(root, path.getParent()); Files.createDirectories(path.getParent());
                Path target = kind == '1' || link.startsWith("/")
                    ? path(root, link.replaceFirst("^/+", "")) : path.getParent().resolve(link).normalize();
                if (!target.startsWith(root)) throw new IOException("Arch link escapes root");
                if (kind == '2') Files.createSymbolicLink(path, path.getParent().relativize(target));
                else hardlinks.add(new Path[]{path, target});
            }
            discard(input, (512 - size % 512) % 512, chunk);
        }
        for (Path[] link : hardlinks) {
            interrupted(); parents(root, link[0].getParent()); parents(root, link[1].getParent());
            if (!Files.isRegularFile(link[1], LinkOption.NOFOLLOW_LINKS) || !link[1].toRealPath().startsWith(root))
                throw new IOException("invalid Arch hardlink target");
            long size = Files.size(link[1]);
            if (size > maxBytes - total) throw new IOException("materialized Arch links exceed budget");
            // Android SELinux can reject link(2) even between app-owned files.
            try (InputStream source = Files.newInputStream(link[1]);
                    OutputStream target = Files.newOutputStream(link[0], StandardOpenOption.CREATE_NEW)) {
                copy(source, target, size, chunk);
            }
            total += size;
            if (Files.getPosixFilePermissions(link[1]).contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE)
                    && !link[0].toFile().setExecutable(true, true)) throw new IOException("cannot set copied executable mode");
        }
        return new Result(count, total);
    }

    private static Map<String, String> parsePax(byte[] data) throws IOException {
        Map<String, String> result = new HashMap<>();
        int offset = 0;
        while (offset < data.length) {
            int cursor = offset, length = 0, digits = 0;
            while (cursor < data.length && data[cursor] != ' ') {
                int digit = data[cursor++] - '0';
                if (digit < 0 || digit > 9 || ++digits > 6) throw new IOException("invalid PAX record length");
                length = length * 10 + digit;
            }
            if (digits == 0 || cursor >= data.length || length <= cursor - offset + 3
                    || length > data.length - offset || data[offset + length - 1] != '\n')
                throw new IOException("truncated PAX record");
            int start = ++cursor, end = offset + length - 1;
            while (cursor < end && data[cursor] != '=') cursor++;
            if (cursor == start || cursor == end) throw new IOException("invalid PAX key");
            String key = utf8(data, start, cursor - start), value = utf8(data, cursor + 1, end - cursor - 1);
            if ((!key.equals("path") && !key.equals("linkpath")) || result.containsKey(key)
                    || value.isEmpty() || value.indexOf('\0') >= 0 || value.length() > 4096)
                throw new IOException("unsupported, duplicate or oversized PAX value");
            result.put(key, value); offset += length;
        }
        return result;
    }

    private static Path path(Path root, String name) throws IOException {
        if (name.isEmpty() || name.length() > 4096 || name.indexOf('\0') >= 0 || Paths.get(name).isAbsolute())
            throw new IOException("invalid Arch path");
        for (Path part : Paths.get(name)) if (part.toString().equals("..")) throw new IOException("Arch path contains parent traversal");
        Path value = root.resolve(name).normalize();
        if (!value.startsWith(root)) throw new IOException("Arch path escapes root");
        return value;
    }

    private static void parents(Path root, Path path) throws IOException {
        Path cursor = root;
        for (Path part : root.relativize(path)) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor)) throw new IOException("Arch write through a symlink");
        }
    }

    private static void interrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Arch installation interrupted");
    }

    private static void checksum(byte[] bytes) throws IOException {
        long expected = octal(bytes, 148, 8), actual = 0;
        for (int i = 0; i < bytes.length; i++) actual += i >= 148 && i < 156 ? 32 : bytes[i] & 255;
        if (expected != actual) throw new IOException("invalid Arch tar checksum");
    }

    private static long octal(byte[] bytes, int start, int length) throws IOException {
        long value = 0;
        for (int i = start; i < start + length; i++) {
            int digit = bytes[i];
            if (digit == 0 || digit == ' ') continue;
            if (digit < '0' || digit > '7' || value > (Long.MAX_VALUE - 7) / 8) throw new IOException("invalid tar number");
            value = value * 8 + digit - '0';
        }
        return value;
    }

    private static String text(byte[] data, int start, int length) throws IOException {
        int end = start;
        while (end < start + length && data[end] != 0) end++;
        return utf8(data, start, end - start);
    }

    private static String utf8(byte[] data, int start, int length) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data, start, length)).toString();
        } catch (CharacterCodingException e) { throw new IOException("invalid UTF-8 in Arch tar", e); }
    }

    private static boolean zero(byte[] bytes) {
        for (byte b : bytes) if (b != 0) return false;
        return true;
    }

    private static void readExactly(InputStream input, byte[] data, int start, int length) throws IOException {
        while (length > 0) {
            interrupted(); int got = input.read(data, start, length);
            if (got < 0) throw new EOFException("truncated Arch archive");
            if (got == 0) { int value = input.read(); if (value < 0) throw new EOFException("truncated Arch archive"); data[start] = (byte)value; got = 1; }
            start += got; length -= got;
        }
    }

    private static void copy(InputStream input, OutputStream output, long size, byte[] chunk) throws IOException {
        while (size > 0) {
            int amount = (int)Math.min(size, chunk.length);
            readExactly(input, chunk, 0, amount); output.write(chunk, 0, amount); size -= amount;
        }
    }

    private static void discard(InputStream input, long size, byte[] chunk) throws IOException {
        while (size > 0) {
            int amount = (int)Math.min(size, chunk.length);
            readExactly(input, chunk, 0, amount); size -= amount;
        }
    }
}
