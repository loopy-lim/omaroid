package dev.loopy.desktop;

import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.UUID;

/** A pinned component bind keeps the installed image and both user profiles immutable. */
final class OmarchyNativeUpdate {
    private static final String BASE = "4491b2dbc8c6e15596ec05c4fbcefbaa2d97814e616dc619dd24be8be9662b92";
    private static final String SHA = "f9bef874e04f4cc16b0e18d579671d002c868927886c4b528eeed1e0307a8955";
    private static final long BASE_BYTES = 17319768;
    private static final long BYTES = 17319752;
    static final String AQUAMARINE_GUEST = "/usr/lib/libaquamarine.so.0.15.1";
    private static final String AQUAMARINE_BASE = "4b662e8a42595592378e970a5bdae1156f93ab909449d01c566be2d2c5bb4461";
    private static final String AQUAMARINE_SHA = "47e20a15c246b73880ec637c5334316ba5b85ade668537aade4d8484aec548a4";
    static final String TOOLKIT_GUEST = "/usr/lib/libhyprtoolkit.so.0.6.0";
    private static final String TOOLKIT_BASE = "fc9424a4436c1bb3f9639ddd77887c7c83c71d4c30786d757102f5816703856a";
    private static final String TOOLKIT_SHA = "2599af0dac9d026d327aacbc594c5ae692cab324ff7092e86480b8772aa43eb9";
    static { System.loadLibrary("loopy_files"); }

    static Path prepare(Context context, Path root) throws IOException {
        return prepareComponent(context, root, "Hyprland", "usr/bin/Hyprland", "omarchy-native/Hyprland",
            BASE, BASE_BYTES, SHA, BYTES);
    }

    static Path prepareToolkit(Context context, Path root) throws IOException {
        return prepareComponent(context, root, "Hyprtoolkit", TOOLKIT_GUEST.substring(1),
            "omarchy-native/hyprtoolkit/libhyprtoolkit.so.0.6.0", TOOLKIT_BASE, 2102288, TOOLKIT_SHA, 2517928);
    }

    static Path prepareAquamarine(Context context, Path root) throws IOException {
        return prepareComponent(context, root, "Aquamarine", AQUAMARINE_GUEST.substring(1),
            "omarchy-native/aquamarine/libaquamarine.so.0.15.1", AQUAMARINE_BASE, 1736888, AQUAMARINE_SHA, 1741376);
    }

    static Path prepareWatchdog(Context context, Path root) throws IOException {
        return prepareComponent(context, root, "HyprlandWatchdog", "usr/bin/start-hyprland",
            "omarchy-watchdog-v4/start-hyprland",
            "29f40097d5fe3ded68c57a9b53d6a39e1051cafb9d05474a205316dfe1baf8d0", 264536,
            "cbbba746c29b30736b04d23501687eadf0e6d36ed4cd9d5c942ad13481b2be7c", 301856);
    }

    private static synchronized Path prepareComponent(Context context, Path root, String component,
            String guest, String asset, String baseHash, long baseBytes, String hash, long bytes) throws IOException {
        Path original = root.resolve(guest);
        if (!original.toRealPath().equals(root.toRealPath().resolve(guest)))
            throw new IOException("Original native component path must not redirect");
        verify(original, baseHash, baseBytes);
        Path files = context.getFilesDir().toPath();
        if (!Files.isDirectory(files, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Owned app data directory required");
        files = files.toRealPath();
        Path target = files.resolve(component + "-" + hash);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            verify(target, hash, bytes);
            return target;
        }
        Path staged = files.resolve(".loopy-native-" + UUID.randomUUID() + ".tmp");
        boolean created = false;
        try {
            Files.createFile(staged, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            created = true;
            String actual;
            try (InputStream source = context.getAssets().open(asset);
                    OutputStream sink = Files.newOutputStream(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                actual = transfer(source, sink, bytes);
            }
            if (!hash.equals(actual)) throw new IOException("Bundled native component identity differs");
            Files.setPosixFilePermissions(staged, PosixFilePermissions.fromString("rwx------"));
            int moved = moveNoReplace(staged.toString(), target.toString());
            if (moved < 0) throw new IOException("Native component publication failed (errno " + -moved + ")");
            verify(target, hash, bytes);
            return target;
        } finally {
            if (created) Files.deleteIfExists(staged);
        }
    }

    private static void verify(Path path, String expected, long bytes) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) != bytes || !Files.isExecutable(path))
            throw new IOException("Regular complete executable native component required");
        try (InputStream source = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            if (!expected.equals(transfer(source, null, bytes))) throw new IOException("Pinned native component identity differs");
        }
    }

    private static String transfer(InputStream source, OutputStream sink, long bytes) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IOException(impossible); }
        byte[] buffer = new byte[65536]; long total = 0; int count;
        while ((count = source.read(buffer)) != -1) {
            if (count == 0 || count > bytes - total) throw new IOException("Native component byte budget exceeded");
            total += count;
            digest.update(buffer, 0, count);
            if (sink != null) sink.write(buffer, 0, count);
        }
        if (total != bytes) throw new IOException("Incomplete native component");
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return hex.toString();
    }

    private static native int moveNoReplace(String staging, String target);
    private OmarchyNativeUpdate() { }
}
