package dev.loopy.desktop;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.attribute.FileTime;

/** Optional derived completion data; never replaces a user's existing cache. */
final class HomeCompletionCache {
    private static final int LIMIT = 1048576;

    static synchronized boolean seed(Path home, Path profile) throws IOException {
        return seed(home, profile, "arch", "5.9.2");
    }

    static synchronized boolean seed(Path home, Path profile, String family, String version) throws IOException {
        if (!("arch".equals(family) && "5.9.2".equals(version)
                || "alpine".equals(family) && "5.9".equals(version)))
            throw new IllegalArgumentException("Pinned shell cache family/version required");
        String name = "zcompdump-" + version;
        if (!Files.isDirectory(home, LinkOption.NOFOLLOW_LINKS)) return false;
        Path source = home.resolve(".cache/zsh/" + name), bytecode = source.resolveSibling(name + ".zwc");
        if (Files.exists(source, LinkOption.NOFOLLOW_LINKS) || Files.exists(bytecode, LinkOption.NOFOLLOW_LINKS)) return false;
        byte[] text = read(profile, family, name), words = read(profile, family, name + ".zwc");
        Path current = home;
        for (String component : new String[]{".cache", "zsh"}) {
            current = current.resolve(component);
            try { Files.createDirectory(current); } catch (FileAlreadyExistsException exists) { }
            if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)
                    || !current.toRealPath().equals(home.toRealPath().resolve(home.relativize(current)))) return false;
        }
        if (!publish(source, text, null)) return false;
        // Zsh's source lookup must see the compiled file newer than its text.
        // Adjust only this newly published, app-derived cache, never existing user data.
        FileTime newer = FileTime.fromMillis(Files.getLastModifiedTime(source).toMillis() + 2000);
        return publish(bytecode, words, newer);
    }

    private static byte[] read(Path profile, String family, String name) throws IOException {
        Path source = profile.resolve("usr/share/loopy/shell/" + family + "/" + name);
        if (!Files.isDirectory(profile, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                || !source.toRealPath().equals(profile.toRealPath().resolve("usr/share/loopy/shell/" + family + "/" + name)))
            throw new IOException("Regular prepared completion payload required");
        try (java.io.InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(LIMIT + 1);
            if (bytes.length == 0 || bytes.length > LIMIT) throw new IOException("Prepared completion byte budget");
            return bytes;
        }
    }

    private static boolean publish(Path target, byte[] bytes, FileTime modified) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), ".loopy-cache-", ".tmp");
        try {
            Files.write(temporary, bytes);
            if (modified != null) Files.setLastModifiedTime(temporary, modified);
            return CacheFilePublisher.publish(temporary, target);
        } finally { Files.deleteIfExists(temporary); }
    }
    private HomeCompletionCache() { }
}
