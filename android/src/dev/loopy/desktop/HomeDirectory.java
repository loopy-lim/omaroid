package dev.loopy.desktop;

import android.content.Context;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

/** Bundle updates replace executables, while the user's HOME stays at a stable path. */
final class HomeDirectory {
    private static final long TEMPLATE_LIMIT = 16L * 1024 * 1024;
    static Path directory(Context context, Path rootfs) throws IOException {
        return initialize(context.getFilesDir().toPath(),rootfs);
    }
    static synchronized Path initialize(Path files, Path rootfs) throws IOException {
        Path home = files.resolve("linux-home");
        if (Files.exists(home,LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(home,LinkOption.NOFOLLOW_LINKS)) throw new IOException("Linux HOME is not a regular directory");
            return home;
        }
        Path temporary = home.resolveSibling("linux-home-init-" + UUID.randomUUID());
        Files.createDirectory(temporary);
        try {
            Path source = rootfs.resolve("root");
            if (Files.isDirectory(source,LinkOption.NOFOLLOW_LINKS)) {
                Files.walkFileTree(source,java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class),32,
                    new SimpleFileVisitor<Path>() {
                        long bytes;
                        int entries;
                        private void count() throws IOException {
                            if (++entries > 4096) throw new IOException("Linux HOME template entry limit");
                        }
                        @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attrs) throws IOException {
                            count();
                            Files.createDirectories(temporary.resolve(source.relativize(path)));
                            return FileVisitResult.CONTINUE;
                        }
                        @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) throws IOException {
                            count();
                            if (attrs.isDirectory()) throw new IOException("Linux HOME template depth limit");
                            if (attrs.isRegularFile()) {
                                if (attrs.size() > TEMPLATE_LIMIT - bytes) throw new IOException("Linux HOME templates exceed 16MiB");
                                bytes += copyBounded(path,temporary.resolve(source.relativize(path)),TEMPLATE_LIMIT-bytes);
                            }
                            // Shared and other symlinks are created by the guest, never followed.
                            return FileVisitResult.CONTINUE;
                        }
                    });
            }
            Files.move(temporary,home);
            return home;
        } finally {
            if (Files.exists(temporary,LinkOption.NOFOLLOW_LINKS)) {
                Files.walkFileTree(temporary,new SimpleFileVisitor<Path>() {
                    @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        Files.delete(file); return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                        if (error != null) throw error;
                        Files.delete(directory); return FileVisitResult.CONTINUE;
                    }
                });
            }
        }
    }
    private static long copyBounded(Path from, Path to, long limit) throws IOException {
        long bytes = 0;
        try (java.nio.channels.SeekableByteChannel input = Files.newByteChannel(from,
                java.nio.file.StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
             java.io.OutputStream output = Files.newOutputStream(to,java.nio.file.StandardOpenOption.CREATE_NEW)) {
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(8192);
            int got;
            while ((got = input.read(buffer)) != -1) {
                bytes += got;
                if (bytes > limit) throw new IOException("Linux HOME templates exceed 16MiB");
                output.write(buffer.array(),0,got); buffer.clear();
            }
        }
        Files.setPosixFilePermissions(to,Files.getPosixFilePermissions(from,LinkOption.NOFOLLOW_LINKS));
        return bytes;
    }
    private HomeDirectory() { }
}
