package dev.loopy.desktop;

import android.content.Context;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/** Versioned app-owned rootfs; upgrades never overwrite a previous guest's data. */
public final class RootfsInstaller {
    // install holds the class monitor. Android updates use a new immutable APK path.
    private static String cachedApkPath, cachedAssetHash;

    public static synchronized Path install(Context context) throws Exception {
        String hash = assetHash(context);
        Path files = context.getFilesDir().toPath();
        Path root = files.resolve("rootfs-" + hash.substring(0, 16));
        if (Files.isRegularFile(root.resolve(".loopy-ready"))) {
            String recorded = new String(Files.readAllBytes(root.resolve(".loopy-ready")), StandardCharsets.UTF_8);
            if (!recorded.equals(hash)) throw new java.io.IOException("rootfs version marker mismatch");
            return root;
        }
        if (Files.exists(root)) throw new java.io.IOException("incomplete rootfs preserved: " + root);
        Path staging = files.resolve("rootfs-staging-" + UUID.randomUUID());
        Files.createDirectory(staging);
        try (InputStream archive = new GZIPInputStream(context.getAssets().open("rootfs.tar.gz"))) {
            TarArchive.extract(archive, staging, TarArchive.VERIFIED_ROOTFS_LIMIT_BYTES);
        }
        for (String directory : new String[]{"root", "tmp", "proc", "sys", "dev", "run/loopy"}) {
            Files.createDirectories(staging.resolve(directory));
        }
        Files.write(staging.resolve(".loopy-ready"), hash.getBytes(StandardCharsets.UTF_8));
        Files.move(staging, root);
        return root;
    }

    static synchronized String assetHash(Context context) throws Exception {
        String apkPath = context.getApplicationInfo().sourceDir;
        if (apkPath != null && apkPath.equals(cachedApkPath)) return cachedAssetHash;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream asset = context.getAssets().open("rootfs.tar.gz")) {
            byte[] bytes = new byte[32768];
            int got;
            while ((got = asset.read(bytes)) != -1) digest.update(bytes, 0, got);
        }
        StringBuilder result = new StringBuilder();
        for (byte b : digest.digest()) result.append(String.format("%02x", b & 255));
        String hash = result.toString();
        // Publish only after complete asset IO (including close) has succeeded.
        cachedApkPath = apkPath;
        cachedAssetHash = hash;
        return hash;
    }
}
