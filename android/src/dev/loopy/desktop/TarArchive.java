package dev.loopy.desktop;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/** Restricted ustar extractor. All writes and link targets stay in the rootfs. */
public final class TarArchive {
    private static final long DEFAULT_LIMIT_BYTES = 256L * 1024 * 1024;
    public static final long VERIFIED_ROOTFS_LIMIT_BYTES = 1024L * 1024 * 1024;
    private static final int MAX_ENTRIES = 30000;

    public static void extract(InputStream input, Path destination) throws IOException {
        extract(input, destination, DEFAULT_LIMIT_BYTES);
    }

    public static void extract(InputStream input, Path destination, long maxTotalBytes) throws IOException {
        extract(input, destination, maxTotalBytes, maxTotalBytes, null);
    }

    /** Extract selected bundled data without installing a second complete runtime. */
    public static void extractSelected(InputStream input, Path destination, long maxArchiveBytes,
                                       long maxSelectedBytes, java.util.function.Predicate<String> selection) throws IOException {
        if (selection == null || maxSelectedBytes <= 0 || maxSelectedBytes > maxArchiveBytes)
            throw new IllegalArgumentException("bounded archive selection required");
        extract(input, destination, maxArchiveBytes, maxSelectedBytes, selection);
    }

    private static void extract(InputStream input, Path destination, long maxTotalBytes, long maxSelectedBytes,
                                java.util.function.Predicate<String> selection) throws IOException {
        if (maxTotalBytes <= 0 || maxTotalBytes > VERIFIED_ROOTFS_LIMIT_BYTES) {
            throw new IllegalArgumentException("invalid extraction byte limit");
        }
        Files.createDirectories(destination);
        Path root = destination.toRealPath();
        byte[] header = new byte[512];
        List<Path[]> hardLinks = new ArrayList<>();
        long total = 0;
        long selectedBytes = 0;
        int count = 0;
        while (readBlock(input, header)) {
            if (isZero(header)) break;
            if (++count > MAX_ENTRIES) throw new IOException("too many archive entries");
            validateChecksum(header);
            String name = text(header, 0, 100);
            String prefix = text(header, 345, 155);
            if (!prefix.isEmpty()) name = prefix + "/" + name;
            Path path = safePath(root, name);
            long size = octal(header, 124, 12);
            if (size > maxTotalBytes - total) throw new IOException("rootfs exceeds extraction limit");
            total += size;
            char kind = (char) header[156];
            if (selection != null) {
                if (!selection.test(name)) {
                    skipExactly(input, size + (512 - size % 512) % 512);
                    continue;
                }
                if (kind != '0' && kind != 0 && kind != '5') throw new IOException("selected profile must contain regular files only");
                if (size > maxSelectedBytes - selectedBytes) throw new IOException("selected profile exceeds extraction limit");
                selectedBytes += size;
            }
            if (kind == '5') {
                checkParents(root, path);
                if (Files.isSymbolicLink(path)) throw new IOException("directory is a symlink");
                Files.createDirectories(path);
            } else if (kind == '0' || kind == 0) {
                if (path.equals(root)) throw new IOException("file replaces rootfs directory");
                checkParents(root, path.getParent());
                Files.createDirectories(path.getParent());
                try (OutputStream output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
                    copyExactly(input, output, size);
                }
                if ((octal(header, 100, 8) & 0100) != 0 && !path.toFile().setExecutable(true, true)) {
                    throw new IOException("cannot set executable mode: " + name);
                }
                skipExactly(input, (512 - size % 512) % 512);
                continue;
            } else if (kind == '2' || kind == '1') {
                if (path.equals(root)) throw new IOException("link replaces rootfs directory");
                checkParents(root, path.getParent());
                Files.createDirectories(path.getParent());
                String link = text(header, 157, 100);
                Path target = kind == '1' || link.startsWith("/")
                    ? safePath(root, link.replaceFirst("^/+", ""))
                    : path.getParent().resolve(link).normalize();
                if (!target.startsWith(root)) throw new IOException("link escapes rootfs: " + name);
                if (kind == '2') Files.createSymbolicLink(path, path.getParent().relativize(target));
                else hardLinks.add(new Path[]{path, target});
            } else {
                throw new IOException("unsupported archive entry type: " + kind);
            }
            skipExactly(input, size + (512 - size % 512) % 512);
        }
        for (Path[] link : hardLinks) {
            checkParents(root, link[0].getParent());
            checkParents(root, link[1].getParent());
            if (!link[1].toRealPath().startsWith(root) || !Files.isRegularFile(link[1], LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("invalid hard link target");
            }
            // Ordinary Android app SELinux contexts may reject link(2), including
            // links between two app-owned files. Immutable package aliases can
            // safely use independent copies; account for their real disk cost.
            long bytes = Files.size(link[1]);
            if (bytes > maxTotalBytes - total) throw new IOException("rootfs exceeds extraction limit");
            total += bytes;
            Files.copy(link[1], link[0], LinkOption.NOFOLLOW_LINKS);
            if (Files.getPosixFilePermissions(link[1]).contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE)
                    && !link[0].toFile().setExecutable(true, true))
                throw new IOException("cannot set materialized executable mode");
        }
    }

    private static Path safePath(Path root, String value) throws IOException {
        if (value.isEmpty() || Paths.get(value).isAbsolute()) throw new IOException("invalid archive path");
        Path path = root.resolve(value).normalize();
        if (!path.startsWith(root)) throw new IOException("archive path escapes rootfs");
        return path;
    }

    private static void checkParents(Path root, Path path) throws IOException {
        Path cursor = root;
        for (Path segment : root.relativize(path)) {
            cursor = cursor.resolve(segment);
            if (Files.isSymbolicLink(cursor)) throw new IOException("archive writes through a symlink");
        }
    }

    private static void validateChecksum(byte[] header) throws IOException {
        long expected = octal(header, 148, 8);
        long actual = 0;
        for (int i = 0; i < header.length; i++) actual += i >= 148 && i < 156 ? 32 : header[i] & 255;
        if (expected != actual) throw new IOException("corrupt tar header checksum");
    }

    private static long octal(byte[] bytes, int offset, int size) throws IOException {
        long value = 0;
        for (int i = offset; i < offset + size; i++) {
            int digit = bytes[i];
            if (digit == 0 || digit == ' ') continue;
            if (digit < '0' || digit > '7' || value > (Long.MAX_VALUE - 7) / 8) {
                throw new IOException("invalid tar numeric field");
            }
            value = value * 8 + digit - '0';
        }
        return value;
    }

    private static String text(byte[] bytes, int offset, int size) {
        int end = offset;
        while (end < offset + size && bytes[end] != 0) end++;
        return new String(bytes, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static boolean readBlock(InputStream input, byte[] block) throws IOException {
        int first = input.read();
        if (first == -1) return false;
        block[0] = (byte) first;
        int offset = 1;
        while (offset < block.length) {
            int got = input.read(block, offset, block.length - offset);
            if (got < 0) throw new EOFException("truncated tar header");
            offset += got;
        }
        return true;
    }

    private static boolean isZero(byte[] bytes) {
        for (byte b : bytes) if (b != 0) return false;
        return true;
    }

    private static void copyExactly(InputStream input, OutputStream output, long size) throws IOException {
        byte[] chunk = new byte[16384];
        while (size > 0) {
            int got = input.read(chunk, 0, (int) Math.min(chunk.length, size));
            if (got < 0) throw new EOFException("truncated tar body");
            output.write(chunk, 0, got);
            size -= got;
        }
    }

    private static void skipExactly(InputStream input, long size) throws IOException {
        while (size > 0) {
            long skipped = input.skip(size);
            if (skipped == 0) {
                if (input.read() == -1) throw new EOFException("truncated tar padding");
                skipped = 1;
            }
            size -= skipped;
        }
    }
}
