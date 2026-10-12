package dev.loopy.desktop;

import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONObject;

/** Kernel no-replace proof confined to new public instrumentation directories. */
final class OmarchyCacheCollisionFixture {
    static JSONObject verify(Path publicHome, Path payload) throws Exception {
        String name = "zcompdump-5.9.2";
        Path cache = publicHome.resolve(".cache/zsh/" + name);
        String before = Files.readString(cache);
        Path temporary = cache.resolveSibling(".loopy-cache-collision.tmp");
        try {
            Files.writeString(temporary, "PUBLIC_NEW_CACHE");
            require(!CacheFilePublisher.publish(temporary, cache), "regular destination collision");
            require(Files.readString(cache).equals(before)
                && Files.readString(temporary).equals("PUBLIC_NEW_CACHE"), "existing cache and staging preserved");
        } finally { Files.deleteIfExists(temporary); }
        Path linkedHome = Files.createDirectory(publicHome.resolve("public-linked-home"));
        Path linkedCache = Files.createDirectories(linkedHome.resolve(".cache/zsh")).resolve(name);
        Path absent = publicHome.resolve("public-missing-cache");
        Files.createSymbolicLink(linkedCache, absent);
        require(!HomeCompletionCache.seed(linkedHome, payload), "existing user link skipped");
        Path linkTemporary = linkedCache.resolveSibling(".loopy-cache-collision.tmp");
        try {
            Files.writeString(linkTemporary, "PUBLIC_NEW_CACHE");
            require(!CacheFilePublisher.publish(linkTemporary, linkedCache), "broken link collision");
            require(Files.isSymbolicLink(linkedCache) && Files.readSymbolicLink(linkedCache).equals(absent)
                && !Files.exists(absent) && Files.readString(linkTemporary).equals("PUBLIC_NEW_CACHE"), "link and staging preserved");
        } finally { Files.deleteIfExists(linkTemporary); }
        Path outside = Files.createDirectory(publicHome.resolve("public-outside"));
        Path directoryHome = Files.createDirectory(publicHome.resolve("public-directory-link"));
        Files.createSymbolicLink(directoryHome.resolve(".cache"), outside);
        require(!HomeCompletionCache.seed(directoryHome, payload), "cache directory link skipped");
        try (java.util.stream.Stream<Path> contents = Files.list(outside)) {
            require(contents.count() == 0, "linked directory unchanged");
        }
        return new JSONObject().put("regular_target_preserved", true).put("broken_link_preserved", true)
            .put("directory_link_preserved", true).put("source_staging_preserved_on_collision", true)
            .put("existing_cache_skipped", true);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private OmarchyCacheCollisionFixture() { }
}
