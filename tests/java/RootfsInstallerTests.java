package dev.loopy.desktop;

import android.content.Context;
import android.content.res.AssetManager;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.zip.GZIPOutputStream;

/** Execute the real installer/extractor; only APK asset/context IO is simulated. */
public final class RootfsInstallerTests {
    public static void main(String[] arguments) throws Exception {
        Path files = Files.createTempDirectory("loopy-rootfs-cache-");
        try {
            switch (arguments[0]) {
                case "same-apk": sameApk(files); break;
                case "changed-apk": changedApk(files); break;
                case "failed-read": failedRead(files); break;
                case "failed-close": failedClose(files); break;
                case "marker": markerChecked(files); break;
                default: throw new AssertionError("unknown test case");
            }
            System.out.println("PASS rootfs asset cache: " + arguments[0]);
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(files)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(path);
            }
        }
    }
    private static void sameApk(Path files) throws Exception {
        byte[] archive = archive("first");
        AssetManager assets = new AssetManager(archive);
        Context first = context(files, assets, "/data/app/first/base.apk");
        Path root = RootfsInstaller.install(first);
        require(assets.opens == 2, "initial installation must hash and extract asset");
        require(assets.bytesRead >= archive.length * 2, "first hash must read entire asset");
        int bytes = assets.bytesRead;
        require(RootfsInstaller.install(first).equals(root), "repeated install changed rootfs");
        require(assets.opens == 2 && assets.bytesRead == bytes, "same APK reread verified asset");
        AssetManager newContextAssets = new AssetManager(archive);
        newContextAssets.failNextRead = true;
        Context second = context(files, newContextAssets, "/data/app/first/base.apk");
        require(RootfsInstaller.install(second).equals(root), "same APK in another Context missed cache");
        require(newContextAssets.opens == 0 && newContextAssets.bytesRead == 0, "cache keyed by Context rather than APK path");
        require(text(root.resolve("etc/version")).equals("first"), "wrong extracted asset");
    }
    private static void changedApk(Path files) throws Exception {
        AssetManager oldAssets = new AssetManager(archive("old"));
        Path old = RootfsInstaller.install(context(files, oldAssets, "/data/app/old/base.apk"));
        byte[] upgradedArchive = archive("new");
        AssetManager upgradedAssets = new AssetManager(upgradedArchive);
        Path upgraded = RootfsInstaller.install(context(files, upgradedAssets, "/data/app/new/base.apk"));
        require(upgradedAssets.opens == 2, "changed APK path must hash before extracting upgrade");
        require(!old.equals(upgraded), "changed APK reused previous hash");
        require(text(old.resolve("etc/version")).equals("old"), "upgrade overwrote prior guest");
        require(text(upgraded.resolve("etc/version")).equals("new"), "upgrade used wrong asset");
        AssetManager sameBytes = new AssetManager(upgradedArchive);
        require(RootfsInstaller.install(context(files, sameBytes, "/data/app/newer/base.apk")).equals(upgraded), "identical asset changed root");
        require(sameBytes.opens == 1 && sameBytes.bytesRead == upgradedArchive.length, "new APK path must rehash even identical asset");
    }
    private static void failedRead(Path files) throws Exception {
        byte[] archive = archive("retry-read");
        AssetManager assets = new AssetManager(archive);
        assets.failNextRead = true;
        Context context = context(files, assets, "/data/app/read/base.apk");
        rejected(context, "partial asset read");
        require(assets.opens == 1 && assets.bytesRead == 20, "fixture did not fail after a partial read");
        Path root = RootfsInstaller.install(context);
        require(assets.opens == 3, "failed hash was cached instead of retried");
        require(text(root.resolve(".loopy-ready")).equals(hash(archive)), "partial hash survived retry");
        require(text(root.resolve("etc/version")).equals("retry-read"), "retry did not extract full asset");
        RootfsInstaller.install(context);
        require(assets.opens == 3, "successful retry did not populate cache");
    }
    private static void failedClose(Path files) throws Exception {
        byte[] archive = archive("retry-close");
        AssetManager assets = new AssetManager(archive);
        assets.failNextClose = true;
        Context context = context(files, assets, "/data/app/close/base.apk");
        rejected(context, "asset close failure");
        require(assets.opens == 1 && assets.bytesRead == archive.length, "fixture did not fail after complete read");
        Path root = RootfsInstaller.install(context);
        require(assets.opens == 3, "failed close was cached");
        require(text(root.resolve(".loopy-ready")).equals(hash(archive)), "retry cached wrong hash");
    }
    private static void markerChecked(Path files) throws Exception {
        AssetManager assets = new AssetManager(archive("marker"));
        Context context = context(files, assets, "/data/app/marker/base.apk");
        Path root = RootfsInstaller.install(context);
        Files.write(root.resolve(".loopy-ready"), "tampered".getBytes(StandardCharsets.UTF_8));
        rejected(context, "version marker mismatch");
        require(assets.opens == 2, "marker check unnecessarily reread APK asset");
        require(text(root.resolve(".loopy-ready")).equals("tampered"), "bad marker was silently replaced");
    }
    private static void rejected(Context context, String message) throws Exception {
        try { RootfsInstaller.install(context); }
        catch (IOException expected) {
            require(expected.getMessage().contains(message), "failed for another reason: " + expected);
            return;
        }
        throw new AssertionError("expected failure: " + message);
    }
    private static Context context(Path files, AssetManager assets, String sourceDir) {
        return new Context(files.toFile(), assets, sourceDir);
    }
    private static String text(Path path) throws IOException { return new String(Files.readAllBytes(path), StandardCharsets.UTF_8); }
    private static String hash(byte[] value) throws Exception {
        StringBuilder result = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(value)) result.append(String.format("%02x", b & 255));
        return result.toString();
    }
    private static byte[] archive(String version) throws Exception {
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        byte[] content = version.getBytes(StandardCharsets.UTF_8), header = new byte[512];
        field(header, 0, 100, "etc/version"); field(header, 100, 8, "0000644");
        field(header, 124, 12, String.format("%011o", content.length));
        java.util.Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = '0'; field(header, 257, 6, "ustar");
        int checksum = 0;
        for (byte b : header) checksum += b & 255;
        field(header, 148, 8, String.format("%06o", checksum));
        tar.write(header); tar.write(content);
        tar.write(new byte[(512 - content.length % 512) % 512]); tar.write(new byte[1024]);
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) { gzip.write(tar.toByteArray()); }
        return compressed.toByteArray();
    }
    private static void field(byte[] header, int start, int length, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, header, start, Math.min(bytes.length, length - 1));
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
