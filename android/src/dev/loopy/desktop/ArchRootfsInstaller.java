package dev.loopy.desktop;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.UUID;

/** Installs a pinned external Arch image separately; never activates or deletes old versions. */
public final class ArchRootfsInstaller {
    private static final long ARCHIVE_LIMIT = 4L * 1024 * 1024 * 1024;
    private static final long RESERVE = 512L * 1024 * 1024;
    private static final LinkOption[] NOFOLLOW = {LinkOption.NOFOLLOW_LINKS};

    public static final class Spec {
        public final String sha256;
        public final long archiveBytes, materializedBytes;
        public final int entries;

        public Spec(String sha256, long archiveBytes, long materializedBytes, int entries) {
            if (sha256 == null || !sha256.matches("[0-9a-f]{64}") || archiveBytes <= 0 || archiveBytes > ARCHIVE_LIMIT
                    || materializedBytes <= 0 || materializedBytes > ArchTarArchive.MAX_BYTES
                    || entries <= 0 || entries > ArchTarArchive.MAX_ENTRIES)
                throw new IllegalArgumentException("invalid pinned Arch image descriptor");
            this.sha256 = sha256; this.archiveBytes = archiveBytes;
            this.materializedBytes = materializedBytes; this.entries = entries;
        }

        public long requiredSpaceBytes() { return materializedBytes + (long)entries * 8192 + RESERVE; }
    }

    public static final class SpaceRequiredException extends IOException {
        public final long requiredBytes, availableBytes;
        SpaceRequiredException(long required, long available) {
            super("Insufficient space for separate Omarchy runtime");
            requiredBytes = required; availableBytes = available;
        }
    }

    /** Read-only query for installation UI/session selection; incomplete versions are preserved. */
    public static Path installedVersion(Path files, Spec spec) throws IOException {
        if (Files.isSymbolicLink(files) || !Files.isDirectory(files, NOFOLLOW))
            throw new IOException("Arch install directory must be app-owned");
        Path root = files.toRealPath().resolve("omarchy-rootfs-" + spec.sha256);
        if (!Files.exists(root, NOFOLLOW)) return null;
        if (!Files.isDirectory(root, NOFOLLOW) || !ready(root, spec.sha256))
            throw new IOException("Existing incomplete Arch version preserved");
        return root;
    }

    /** Caller supplies Context.getFilesDir(), a trusted catalog spec and an owned document stream. */
    public static synchronized Path install(Path files, InputStream compressed, Spec spec) throws IOException {
        Objects.requireNonNull(compressed, "compressed");
        try (ArchiveSource source = new ArchiveSource(compressed)) {
            Objects.requireNonNull(spec, "spec");
            interrupted();
            if (Files.isSymbolicLink(files) || !Files.isDirectory(files, NOFOLLOW))
                throw new IOException("Arch install directory must be an existing app-owned directory");
            Path storage = files.toRealPath();
            Path lockPath = storage.resolve(".omarchy-install.lock");
            if (Files.isSymbolicLink(lockPath)) throw new IOException("Arch installation lock is a symlink");
            try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock lock = channel.lock()) {
                interrupted();
                cleanupInterruptedStages(storage);
                Path root = storage.resolve("omarchy-rootfs-" + spec.sha256);
                if (Files.exists(root, NOFOLLOW)) {
                    if (!Files.isDirectory(root, NOFOLLOW) || !ready(root, spec.sha256))
                        throw new IOException("Existing incomplete Arch version preserved");
                    return root;
                }
                // Android forbids Files.getFileStore for ordinary app UIDs.
                // File uses statvfs for this app-owned directory; 0 fails closed.
                long available = storage.toFile().getUsableSpace();
                if (available < spec.requiredSpaceBytes()) throw new SpaceRequiredException(spec.requiredSpaceBytes(), available);
                return extract(storage, root, source, spec);
            }
        }
    }

    private static Path extract(Path storage, Path root, ArchiveSource source, Spec spec) throws IOException {
        Path staging = storage.resolve("omarchy-staging-" + UUID.randomUUID());
        Files.createDirectory(staging);
        try {
            source.limit = spec.archiveBytes;
            ArchTarArchive.Result result;
            try (InputStream decoded = new ZstdInputStream(source, ZstdInputStream.MAX_DECODED_BYTES)) {
                result = ArchTarArchive.extract(decoded, staging, spec.materializedBytes, spec.entries);
            }
            if (source.bytes != spec.archiveBytes || !source.sha256().equals(spec.sha256)
                    || result.entries != spec.entries || result.materializedBytes != spec.materializedBytes)
                throw new IOException("Arch image hash, size or extracted inventory differs from catalog");
            Path marker = staging.resolve(".loopy-ready");
            if (Files.exists(marker, NOFOLLOW)) throw new IOException("Archive contains reserved readiness marker");
            interrupted();
            Files.write(marker, spec.sha256.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
            Files.move(staging, root);
            return root;
        } catch (IOException | RuntimeException | Error failure) {
            try { removeOwnedStage(staging); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static boolean ready(Path root, String sha256) throws IOException {
        Path marker = root.resolve(".loopy-ready");
        return Files.isRegularFile(marker, NOFOLLOW) && Files.size(marker) == 64
            && new String(Files.readAllBytes(marker), StandardCharsets.UTF_8).equals(sha256);
    }

    private static void cleanupInterruptedStages(Path storage) throws IOException {
        // This reserved app-private namespace is created only by extract().
        // The process lock prevents removing another live install's stage.
        try (java.nio.file.DirectoryStream<Path> stages = Files.newDirectoryStream(storage, "omarchy-staging-*")) {
            for (Path stage : stages) {
                interrupted();
                if (stage.getFileName().toString().matches("omarchy-staging-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                        && Files.isDirectory(stage, NOFOLLOW)) removeOwnedStage(stage);
            }
        }
    }

    private static void removeOwnedStage(Path staging) throws IOException {
        // walkFileTree does not follow symlinks; cleanup cannot remove their targets.
        if (!Files.exists(staging, NOFOLLOW)) return;
        Files.walkFileTree(staging, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                Files.delete(path); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path path, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(path); return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void interrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Arch installation interrupted");
    }

    private static final class ArchiveSource extends FilterInputStream {
        private final MessageDigest digest;
        private long limit = ARCHIVE_LIMIT, bytes;
        private boolean closed;
        ArchiveSource(InputStream source) throws IOException {
            super(source);
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException unavailable) {
                try { source.close(); } catch (IOException cleanup) { unavailable.addSuppressed(cleanup); }
                throw new IOException("SHA-256 unavailable", unavailable);
            }
        }
        @Override public int read() throws IOException {
            byte[] one = new byte[1]; return read(one, 0, 1) == -1 ? -1 : one[0] & 255;
        }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (closed) throw new IOException("Arch image source is closed");
            interrupted();
            int count = in.read(buffer, offset, Math.min(length, 65536));
            if (count > 0) {
                if (count > limit - bytes) throw new IOException("Compressed Arch image exceeds pinned size");
                digest.update(buffer, offset, count); bytes += count;
            }
            return count;
        }
        String sha256() {
            StringBuilder hash = new StringBuilder();
            for (byte value : digest.digest()) hash.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            return hash.toString();
        }
        @Override public void close() throws IOException {
            if (closed) return; closed = true; in.close();
        }
    }
}
