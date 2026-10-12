package dev.loopy.desktop;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/** Signed remote clients in a separate immutable version; never writes the image or HOME. */
final class RemoteClientRuntime {
    static final String ASSET = "omarchy-remote-client.tar.gz";
    static final String INVENTORY = "omarchy-remote-client.inventory";
    private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;
    private static final long MAX_COMPRESSED = 16L * 1024 * 1024, MAX_BYTES = 64L * 1024 * 1024;
    private RemoteClientRuntime() { }

    static synchronized Path prepare(Context context, Path image) throws Exception {
        Inventory inventory;
        try (InputStream source = context.getAssets().open(INVENTORY)) { inventory = new Inventory(read(source, 1024 * 1024)); }
        Path marker = image.resolve(".loopy-ready");
        if (!Files.isDirectory(image, NOFOLLOW) || !Files.isRegularFile(marker, NOFOLLOW)
                || Files.size(marker) != 64 || !new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).equals(inventory.base))
            throw new IOException("Remote client requires its verified complete Omarchy image");
        Path files = context.getFilesDir().toPath().toRealPath();
        Path destination = files.resolve(".omarchy-remote-" + inventory.hash);
        if (Files.exists(destination, NOFOLLOW)) {
            inventory.verify(destination); inventory.refreshIconCacheTimes(destination); return destination;
        }
        Path staging = files.resolve(".remote-staging-" + UUID.randomUUID());
        Files.createDirectory(staging);
        Files.setPosixFilePermissions(staging, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        try {
            try (Counted source = new Counted(context.getAssets().open(ASSET));
                    GZIPInputStream gzip = new GZIPInputStream(source)) {
                ArchTarArchive.Result result = ArchTarArchive.extract(gzip, staging, inventory.bytes, inventory.entries);
                if (result.entries != inventory.entries || result.materializedBytes != inventory.bytes
                        || source.bytes != inventory.compressed || !source.hash().equals(inventory.hash))
                    throw new IOException("Remote client archive identity or dimensions differ");
            }
            inventory.verify(staging);
            inventory.refreshIconCacheTimes(staging);
            try { Files.move(staging, destination); }
            catch (FileAlreadyExistsException collision) { inventory.verify(destination); }
            inventory.verify(destination);
            inventory.refreshIconCacheTimes(destination);
            return destination;
        } finally { remove(staging); }
    }

    private static byte[] read(InputStream source, int maximum) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int n;
        while ((n = source.read(buffer)) != -1) {
            if (n == 0 || n > maximum - output.size()) throw new IOException("Remote metadata exceeds its budget");
            output.write(buffer, 0, n);
        }
        return output.toByteArray();
    }

    private static String digest(Path path) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (InputStream source = Files.newInputStream(path, NOFOLLOW)) {
            byte[] buffer = new byte[32768]; int n;
            while ((n = source.read(buffer)) != -1) hash.update(buffer, 0, n);
        }
        return hex(hash.digest());
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return result.toString();
    }

    private static final class Counted extends FilterInputStream {
        long bytes; final MessageDigest digest;
        Counted(InputStream input) throws Exception { super(input); digest = MessageDigest.getInstance("SHA-256"); }
        @Override public int read() throws IOException {
            int value = in.read(); if (value != -1) { add(1); digest.update((byte)value); } return value;
        }
        @Override public int read(byte[] buffer, int offset, int size) throws IOException {
            int n = in.read(buffer, offset, size); if (n > 0) { add(n); digest.update(buffer, offset, n); } return n;
        }
        private void add(int n) throws IOException {
            if (n > MAX_COMPRESSED - bytes) throw new IOException("Remote asset exceeds its byte budget"); bytes += n;
        }
        String hash() { return hex(digest.digest()); }
    }

    private static final class Inventory {
        final Map<String, String[]> files = new HashMap<>();
        final Set<String> allowed = new HashSet<>();
        final String hash, base; final long compressed, bytes; final int entries;
        Inventory(byte[] data) throws IOException {
            String[] lines = new String(data, StandardCharsets.UTF_8).split("\n");
            String[] names = {"schema", "archive_sha256", "archive_bytes", "materialized_bytes", "entries", "base_archive_sha256"};
            if (lines.length < 7) throw new IOException("Incomplete remote client inventory");
            String[] values = new String[6];
            for (int i = 0; i < 6; i++) {
                String[] fields = lines[i].split("\t", -1);
                if (fields.length != 2 || !fields[0].equals(names[i])) throw new IOException("Unknown remote client metadata");
                values[i] = fields[1];
            }
            hash = values[1]; base = values[5];
            try {
                compressed = Long.parseLong(values[2]); bytes = Long.parseLong(values[3]); entries = Integer.parseInt(values[4]);
            } catch (NumberFormatException invalid) { throw new IOException("Invalid remote archive dimensions", invalid); }
            if (!values[0].equals("1") || !hash.matches("[0-9a-f]{64}") || !base.matches("[0-9a-f]{64}")
                    || compressed <= 0 || compressed > MAX_COMPRESSED || bytes <= 0 || bytes > MAX_BYTES || entries <= 0 || entries > 5000)
                throw new IOException("Unsupported remote client inventory");
            for (int i = 6; i < lines.length; i++) {
                String[] entry = lines[i].split("\t", -1);
                if (entry.length < 2 || entry.length > 4 || !java.util.Arrays.asList("f", "l", "d").contains(entry[0]))
                    throw new IOException("Invalid remote inventory entry");
                Path relative = Paths.get(entry[1]);
                if (relative.isAbsolute() || relative.toString().isEmpty() || entry[1].contains("..")
                        || files.put(entry[1], entry) != null) throw new IOException("Unsafe remote inventory path");
                if (entry[0].equals("f") && (entry.length != 4 || !entry[2].matches("[0-9]{1,4}") || !entry[3].matches("[0-9a-f]{64}"))
                        || entry[0].equals("l") && entry.length != 3 || entry[0].equals("d") && entry.length != 2)
                    throw new IOException("Invalid remote entry identity");
                allowed.add(entry[1]);
                for (Path parent = relative.getParent(); parent != null; parent = parent.getParent()) allowed.add(parent.toString());
            }
            if (files.size() != entries) throw new IOException("Remote inventory entry count differs");
        }

        void verify(Path directory) throws Exception {
            if (!Files.isDirectory(directory, NOFOLLOW)) throw new IOException("Regular remote client directory required");
            Path root = directory.toRealPath();
            for (Map.Entry<String, String[]> item : files.entrySet()) {
                Path path = root.resolve(item.getKey()); String[] entry = item.getValue();
                requireParents(root, path.getParent());
                if (entry[0].equals("f")) {
                    if (!Files.isRegularFile(path, NOFOLLOW)
                            || !digest(path).equals(entry[3]) || (Integer.parseInt(entry[2]) & 0100) != 0 && !Files.isExecutable(path))
                        throw new IOException("Existing remote file identity differs; data preserved");
                } else if (entry[0].equals("d")) {
                    if (!Files.isDirectory(path, NOFOLLOW)) throw new IOException("Remote directory redirects: " + item.getKey());
                } else if (!Files.isSymbolicLink(path) || !Files.readSymbolicLink(path).toString().equals(entry[2]))
                    throw new IOException("Remote library link differs; data preserved");
            }
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.collect(java.util.stream.Collectors.toList()))
                    if (!path.equals(root) && !allowed.contains(root.relativize(path).toString()) && !caseAlias(root, path))
                        throw new IOException("Unexpected remote version contents; data preserved: " + root.relativize(path));
            }
        }

        void refreshIconCacheTimes(Path directory) throws IOException {
            // GTK rejects a cache older than its theme directory. Extraction
            // creates those directories anew; only adjust verified shipped caches.
            for (String theme : new String[]{"Adwaita", "hicolor"}) {
                String name = "usr/share/icons/" + theme + "/icon-theme.cache";
                String[] entry = files.get(name);
                if (entry == null) continue;
                if (!entry[0].equals("f")) throw new IOException("Regular verified icon cache required");
                Path cache = directory.resolve(name);
                FileTime themeTime = Files.getLastModifiedTime(cache.getParent(), NOFOLLOW);
                if (Files.getLastModifiedTime(cache, NOFOLLOW).compareTo(themeTime) < 0)
                    Files.getFileAttributeView(cache, BasicFileAttributeView.class, NOFOLLOW).setTimes(themeTime, null, null);
            }
        }

        private boolean caseAlias(Path root, Path path) throws IOException {
            // The Android image has a case-sensitive filesystem. Host QA may
            // use APFS with folded directory spelling; require the same inode.
            String relative = root.relativize(path).toString();
            for (String expected : allowed)
                if (expected.equalsIgnoreCase(relative) && Files.isSameFile(root.resolve(expected), path)) return true;
            return false;
        }

        private void requireParents(Path root, Path parent) throws IOException {
            Path current = root;
            for (Path segment : root.relativize(parent)) {
                current = current.resolve(segment);
                if (Files.isSymbolicLink(current)) throw new IOException("Remote version path redirects");
            }
        }
    }

    private static void remove(Path directory) throws IOException {
        if (!Files.exists(directory, NOFOLLOW)) return;
        Files.walkFileTree(directory, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path folder, IOException error) throws IOException {
                if (error != null) throw error; Files.delete(folder); return FileVisitResult.CONTINUE;
            }
        });
    }
}
