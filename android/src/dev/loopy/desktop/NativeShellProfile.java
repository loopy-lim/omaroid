package dev.loopy.desktop;

import android.content.Context;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** App-owned prompt choices; the user's rc/history and the complete Mac profile survive. */
final class NativeShellProfile {
    static final String GUEST = "/usr/share/loopy/native-shell";
    static String mode(Context context) {
        return "mac".equals(context.getSharedPreferences("native-shell-preferences", 0)
            .getString("mode", "native")) ? "mac" : "native";
    }
    static synchronized void choose(Context context, String mode) throws Exception {
        if (!mode.equals("native") && !mode.equals("mac")) throw new IllegalArgumentException("Unknown shell mode");
        if (!context.getSharedPreferences("native-shell-preferences", 0).edit().putString("mode", mode).commit())
            throw new java.io.IOException("터미널 설정을 저장하지 못했습니다.");
        publishMode(context, mode);
    }
    private static void publishMode(Context context, String mode) throws Exception {
        Path directory = context.getFilesDir().toPath().resolve("wayland");
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, ".shell-mode-", ".new");
        try {
            TextFiles.writeString(temporary, mode + "\n");
            Files.move(temporary, directory.resolve("shell-mode"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    static synchronized Path prepare(Context context, Path profile) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        for (String name : new String[]{"fast.zsh", "wrapper.zsh"}) {
            try (InputStream source = context.getAssets().open("native-shell/" + name)) {
                byte[] data = source.readNBytes(65537);
                if (data.length == 0 || data.length > 65536) throw new java.io.IOException("Bounded native shell profile required");
                entries.put(name, data);
            }
        }
        Path shell = profile.resolve(RuntimeProfile.SHELL);
        for (String name : new String[]{"zshrc", "zshrc.zwc"}) {
            Path source = shell.resolve(name);
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                    || !source.toRealPath().equals(profile.toRealPath().resolve(RuntimeProfile.SHELL + "/" + name)))
                throw new java.io.IOException("Regular prepared full shell source required");
            try (InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(1048577);
                if (bytes.length == 0 || bytes.length > 1048576) throw new java.io.IOException("Full shell byte budget");
                entries.put(name.equals("zshrc") ? "full.zsh" : "full.zsh.zwc", bytes);
            }
        }
        entries.put("no-bytecode", new byte[0]);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            digest.update(entry.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8)); digest.update((byte)0);
            digest.update(entry.getValue());
        }
        StringBuilder value = new StringBuilder();
        for (byte item : digest.digest()) value.append(String.format("%02x", item & 255));
        String hash = value.toString();
        Path destination = context.getFilesDir().toPath().resolve(".native-shell-" + hash);
        if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            Path staging = destination.resolveSibling(".native-shell-staging-" + UUID.randomUUID());
            Files.createDirectory(staging);
            try {
                for (Map.Entry<String, byte[]> entry : entries.entrySet()) Files.write(staging.resolve(entry.getKey()), entry.getValue());
                Files.setLastModifiedTime(staging.resolve("full.zsh.zwc"),
                    FileTime.fromMillis(Files.getLastModifiedTime(staging.resolve("full.zsh")).toMillis() + 2000));
                Files.setLastModifiedTime(staging.resolve("no-bytecode"), FileTime.fromMillis(0));
                TextFiles.writeString(staging.resolve(".ready"), hash);
                Files.move(staging, destination);
            } finally {
                for (String name : entries.keySet()) Files.deleteIfExists(staging.resolve(name));
                Files.deleteIfExists(staging.resolve(".ready")); Files.deleteIfExists(staging);
            }
        }
        if (!Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(destination.resolve(".ready"), LinkOption.NOFOLLOW_LINKS)
                || !TextFiles.readString(destination.resolve(".ready")).equals(hash))
            throw new java.io.IOException("Native shell profile is incomplete; existing data preserved");
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            Path path = destination.resolve(entry.getKey());
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || !java.util.Arrays.equals(Files.readAllBytes(path), entry.getValue()))
                throw new java.io.IOException("Native shell profile bytes differ; existing data preserved");
        }
        publishMode(context, mode(context));
        return destination;
    }
    private NativeShellProfile() { }
}
