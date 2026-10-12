package dev.loopy.desktop;

import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/** Restore the omitted public CA extraction through a bind, preserving custom trust stores. */
final class RuntimeTrust {
    static final String GUEST = "etc/ca-certificates/extracted/tls-ca-bundle.pem";
    static final String SOURCE = "usr/share/ca-certificates/trust-source/mozilla.trust.p11-kit";
    private static final String SOURCE_HASH = "f1f3fabd78e17d7436093b5c69b91e4ac898d6b57ff3bb20f0de7ae22f3d4d55";
    private static final String BUNDLE_HASH = "5a88c31547f4676417351019576c7e8eaf8f724ff21105a9ee586ffa83866c88";

    static Path prepare(Context context, Path root) throws IOException {
        if (!needsDefault(root)) return null;
        byte[] bytes;
        try (InputStream input = context.getAssets().open("omarchy-native/mozilla-ca-anchors.pem")) {
            bytes = OmarchySessionBridge.bounded(input);
        }
        return publish(context.getFilesDir().toPath(), bytes);
    }

    static boolean needsDefault(Path root) throws IOException {
        Path source = root.resolve(SOURCE), destination = root.resolve(GUEST);
        if (!regular(root, SOURCE) || Files.size(source) != 1071211
                || !OmarchySessionBridge.hash(Files.readAllBytes(source)).equals(SOURCE_HASH)) return false;
        if (!destination.getParent().toRealPath().equals(root.toRealPath().resolve(GUEST).getParent())) return false;
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
                && (!regular(root, GUEST) || Files.size(destination) != 0
                    || !Files.getPosixFilePermissions(destination).isEmpty())) return false;
        for (String base : new String[]{"etc/ca-certificates/trust-source", "usr/share/ca-certificates/trust-source"}) {
            for (String kind : new String[]{"anchors", "blocklist"}) {
                Path directory = root.resolve(base).resolve(kind);
                if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                        || !directory.toRealPath().equals(root.toRealPath().resolve(base).resolve(kind))) return false;
                try (java.util.stream.Stream<Path> entries = Files.list(directory)) {
                    if (entries.findAny().isPresent()) return false;
                }
            }
        }
        return true;
    }

    private static boolean regular(Path root, String relative) throws IOException {
        Path path = root.resolve(relative);
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            && path.toRealPath().equals(root.toRealPath().resolve(relative));
    }

    static Path publish(Path files, byte[] bytes) throws IOException {
        if (bytes.length != 181603 || !OmarchySessionBridge.hash(bytes).equals(BUNDLE_HASH))
            throw new IOException("Pinned public CA bundle differs");
        Path target = files.toRealPath().resolve(".mozilla-ca-" + BUNDLE_HASH + ".pem");
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS))
            try { Files.write(target, bytes, StandardOpenOption.CREATE_NEW); }
            catch (java.nio.file.FileAlreadyExistsException raced) { /* Verify the winning publisher below. */ }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || Files.size(target) != bytes.length
                || !Arrays.equals(Files.readAllBytes(target), bytes))
            throw new IOException("Existing public CA bundle differs; file preserved");
        return target;
    }

    private RuntimeTrust() { }
}
