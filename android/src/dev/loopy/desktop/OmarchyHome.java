package dev.loopy.desktop;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

/** Original Omarchy user data lives separately from the pre-existing Linux HOME. */
final class OmarchyHome {
    private static final long LIMIT = 192L * 1024 * 1024;
    private static final int ENTRIES = 32768;
    private static final String PREFIX = ".omarchy-home-init-";

    static synchronized Path initialize(Path files, Path root) throws IOException {
        requireDirectory(files);
        Path home = files.resolve("omarchy-home");
        if (Files.exists(home, LinkOption.NOFOLLOW_LINKS)) {
            requireDirectory(home); seedBranding(root, home); return home;
        }
        Path staging = files.resolve(PREFIX + UUID.randomUUID()); Files.createDirectory(staging);
        try {
            Budget budget = new Budget();
            copyTemplate(root, "etc/skel", staging, budget);
            copyTemplate(root, "usr/share/omarchy/config", staging.resolve(".config"), budget);
            seedBranding(root, staging);
            carryShell(files.resolve("linux-home"), staging, ".zshrc", "source /usr/share/loopy/shell/zshrc\n");
            carryShell(files.resolve("linux-home"), staging, ".tmux.conf", "source-file /usr/share/loopy/shell/tmux.conf\n");
            carryShell(files.resolve("linux-home"), staging, ".p10k.zsh", null);
            HomeFilePublisher.publish(staging, home);
            requireDirectory(home);
            return home;
        } finally { removeStaging(staging); }
    }

    private static void seedBranding(Path root, Path home) throws IOException {
        Path directory = home;
        for (String part : new String[]{".config", "omarchy", "branding"}) {
            directory = directory.resolve(part);
            if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
                // A user-managed redirect or file is never followed or replaced.
                if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
            } else Files.createDirectory(directory);
        }
        seedArtwork(root, directory, "logo.txt", "screensaver.txt");
        seedArtwork(root, directory, "icon.txt", "about.txt");
    }

    private static void seedArtwork(Path root, Path directory, String original, String name) throws IOException {
        Path target = directory.resolve(name);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return;
        Path source = root.resolve("usr/share/omarchy").resolve(original);
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                || !source.toRealPath().equals(root.toRealPath().resolve("usr/share/omarchy").resolve(original)))
            throw new IOException("Regular pinned Omarchy artwork required");
        Path staged = directory.resolve(".loopy-art-" + UUID.randomUUID() + ".tmp");
        try {
            copy(source, staged, 65536);
            HomeFilePublisher.publishArtwork(staged, target);
        } finally { Files.deleteIfExists(staged); }
    }

    private static void copyTemplate(Path root, String relative, Path destination, Budget budget) throws IOException {
        Path source = root.resolve(relative);
        requireDirectory(source);
        if (!source.toRealPath().equals(root.toRealPath().resolve(relative))) throw new IOException("Regular pinned HOME template required");
        Files.walkFileTree(source, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), 32,
            new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) throws IOException {
                    budget.entry();
                    Path target = destination.resolve(source.relativize(path));
                    Files.createDirectories(target); requireDirectory(target);
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                    budget.entry(); Path target = destination.resolve(source.relativize(path));
                    if (attributes.isRegularFile()) {
                        if (attributes.size() > LIMIT - budget.bytes) throw new IOException("Omarchy HOME template byte budget");
                        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) budget.bytes += copy(path, target, LIMIT - budget.bytes);
                    } else if (attributes.isSymbolicLink()) {
                        Path link = Files.readSymbolicLink(path);
                        if (link.toString().length() > 4096) throw new IOException("Omarchy HOME template link budget");
                        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(target, link);
                    } else throw new IOException("Unsupported or too deep Omarchy HOME template");
                    return FileVisitResult.CONTINUE;
                }
            });
    }

    private static void carryShell(Path previous, Path staging, String name, String fallback) throws IOException {
        Path target = staging.resolve(name);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return;
        Path source = previous.resolve(name);
        if (Files.isDirectory(previous, LinkOption.NOFOLLOW_LINKS) && Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS))
            copy(source, target, 2L * 1024 * 1024);
        else if (Files.isDirectory(previous, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(source))
            Files.createSymbolicLink(target, Path.of("/mnt/previous-home/" + name));
        else if (fallback != null) TextFiles.writeString(target, fallback, StandardOpenOption.CREATE_NEW);
    }

    private static long copy(Path source, Path target, long limit) throws IOException {
        long bytes = 0;
        try (java.io.InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
             java.io.OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
            byte[] buffer = new byte[65536]; int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > limit - bytes) throw new IOException("Omarchy HOME copy byte budget");
                output.write(buffer, 0, count); bytes += count;
            }
        }
        Files.setPosixFilePermissions(target, Files.getPosixFilePermissions(source, LinkOption.NOFOLLOW_LINKS));
        return bytes;
    }

    private static void requireDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Regular Omarchy HOME directory required");
    }

    private static void removeStaging(Path staging) throws IOException {
        if (!Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(staging, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) throws IOException {
                Files.delete(path); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path path, IOException error) throws IOException {
                if (error != null) throw error; Files.delete(path); return FileVisitResult.CONTINUE;
            }
        });
    }
    private static final class Budget {
        long bytes; int entries;
        void entry() throws IOException { if (++entries > ENTRIES) throw new IOException("Omarchy HOME template entry budget"); }
    }
    private OmarchyHome() { }
}
