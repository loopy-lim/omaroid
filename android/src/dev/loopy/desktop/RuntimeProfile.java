package dev.loopy.desktop;

import android.content.Context;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/** Reuse the APK's portable shell data in Arch without installing Alpine or changing HOME. */
final class RuntimeProfile {
    static final String SHELL = "usr/share/loopy/shell";
    static final String PLUGINS = "usr/share/zsh/plugins";
    static final String ASSET = "arch-profile.tar.gz";
    private static String cachedApkPath, cachedAsset, cachedHash;
    private RuntimeProfile() { }

    static synchronized Path prepare(Context context) throws Exception {
        return prepare(context, ASSET, "arch", "5.9.2");
    }

    static synchronized Path prepareAlpine(Context context) throws Exception {
        return prepare(context, "alpine-profile.tar.gz", "alpine", "5.9");
    }

    private static Path prepare(Context context, String asset, String family, String version) throws Exception {
        String hash = assetHash(context, asset);
        Path files = context.getFilesDir().toPath();
        Path destination = files.resolve("." + family + "-shell-" + hash);
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            requireReady(destination, hash, family, version);
            return destination;
        }
        Path staging = files.resolve("." + family + "-shell-staging-" + UUID.randomUUID());
        Files.createDirectory(staging);
        try {
            try (GZIPInputStream source = new GZIPInputStream(context.getAssets().open(asset))) {
                TarArchive.extractSelected(source, staging, 16L * 1024 * 1024, 8L * 1024 * 1024,
                    name -> name.equals(SHELL) || name.startsWith(SHELL + "/")
                        || name.equals(PLUGINS) || name.startsWith(PLUGINS + "/"));
            }
            makeBytecodeNewer(staging);
            TextFiles.writeString(staging.resolve(".loopy-ready"), hash);
            requireReady(staging, hash, family, version);
            Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE);
            return destination;
        } finally { removeStaging(staging); }
    }

    private static void requireReady(Path directory, String hash, String family, String version) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(directory.resolve(".loopy-ready"), LinkOption.NOFOLLOW_LINKS)
                || !TextFiles.readString(directory.resolve(".loopy-ready")).equals(hash))
            throw new IOException("Portable shell version is incomplete; existing data preserved");
        for (String name : new String[]{SHELL + "/zshrc", SHELL + "/tmux.conf",
                PLUGINS + "/zsh-autosuggestions/zsh-autosuggestions.zsh",
                PLUGINS + "/zsh-syntax-highlighting/zsh-syntax-highlighting.zsh",
                SHELL + "/" + family + "/zcompdump-" + version, SHELL + "/" + family + "/zcompdump-" + version + ".zwc"}) {
            Path path = directory.resolve(name);
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || !path.toRealPath().equals(directory.toRealPath().resolve(name)))
                throw new IOException("Regular bundled portable profile required: " + name);
        }
    }

    private static void makeBytecodeNewer(Path staging) throws IOException {
        try (java.util.stream.Stream<Path> paths = Files.walk(staging)) {
            for (Path path : paths.filter(p -> p.getFileName().toString().endsWith(".zwc"))
                    .collect(java.util.stream.Collectors.toList())) {
                String name = path.getFileName().toString();
                Path source = path.resolveSibling(name.substring(0, name.length() - 4));
                if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Bytecode source pair required");
                Files.setLastModifiedTime(path, FileTime.fromMillis(Files.getLastModifiedTime(source).toMillis() + 2000));
            }
        }
    }

    private static String assetHash(Context context, String asset) throws Exception {
        String apkPath = context.getApplicationInfo().sourceDir;
        if (apkPath != null && apkPath.equals(cachedApkPath) && asset.equals(cachedAsset)) return cachedHash;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream source = context.getAssets().open(asset)) {
            byte[] buffer = new byte[32768]; int count;
            while ((count = source.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        StringBuilder result = new StringBuilder();
        for (byte b : digest.digest()) result.append(String.format("%02x", b & 255));
        cachedApkPath = apkPath; cachedAsset = asset; cachedHash = result.toString(); return cachedHash;
    }

    private static void removeStaging(Path staging) throws IOException {
        if (!Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(staging, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(directory); return FileVisitResult.CONTINUE;
            }
        });
    }
}
