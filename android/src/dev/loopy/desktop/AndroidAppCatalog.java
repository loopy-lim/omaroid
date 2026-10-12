package dev.loopy.desktop;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Generated XDG entries live in app-owned runtime data, outside the user's HOME. */
final class AndroidAppCatalog {
    static final String GUEST = "/run/loopy/android-apps";
    private static final String COMMAND = "/usr/bin/python -B /usr/share/loopy/omarchy-bridge/platform_action.py ";
    private static final String INSIDE = "/usr/bin/python -B /usr/share/loopy/omarchy-bridge/inside_window.py --component ";

    static void publish(Path runtime, List<AndroidApps.Entry> apps) throws IOException {
        if (!Files.isDirectory(runtime, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Regular Android runtime required");
        Path catalog = directory(directory(runtime.resolve("android-apps")).resolve("applications"));
        Set<String> expected = new HashSet<>();
        for (AndroidApps.Entry app : apps) {
            if (!app.component.matches("[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+")) continue;
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(app.component.getBytes(StandardCharsets.UTF_8));
            String name = "loopy-android-" + digest(app.component) + ".desktop";
            put(catalog, name, entry(app.label + " · Android", "inside", encoded)); expected.add(name);
            String external = "loopy-android-" + digest(app.component) + "-external.desktop";
            put(catalog, external, entry(app.label + " · Android 별도 화면", "launch", encoded)); expected.add(external);
        }
        String web = "loopy-android-notion-web.desktop";
        put(catalog, web, "[Desktop Entry]\nType=Application\nName=Notion Web · 내부 브라우저\n"
            + "Exec=/usr/bin/python -B /usr/share/loopy/omarchy-bridge/browser_launch.py -- "
            + "/usr/bin/chromium https://www.notion.so/\nIcon=web-browser\nTerminal=false\n"
            + "Categories=Network;\nStartupNotify=false\n"); expected.add(web);
        String audio = "loopy-android-audio-resume.desktop";
        put(catalog, audio, "[Desktop Entry]\nType=Application\nName=Linux 사운드 재개\n"
            + "Exec=/usr/bin/python -B /usr/share/loopy/omarchy-bridge/audio_control.py --resume\n"
            + "Icon=audio-speakers\nTerminal=false\nCategories=AudioVideo;\nStartupNotify=false\n"); expected.add(audio);
        try (java.nio.file.DirectoryStream<Path> previous = Files.newDirectoryStream(catalog, "loopy-android-*.desktop")) {
            for (Path path : previous) if (!expected.contains(path.getFileName().toString())) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Regular generated launcher entry required");
                Files.delete(path);
            }
        }
    }

    private static String entry(String label, String action, String payload) {
        String name = label.replace("\\", "\\\\").replace("\n", " ").replace("\r", " ").replace("\t", " ");
        String command = "inside".equals(action) ? INSIDE + payload : COMMAND + action + " " + payload;
        return "[Desktop Entry]\nType=Application\nName=" + name + "\nExec=" + command
            + "\nIcon=phone\nTerminal=false\nCategories=Utility;\nStartupNotify=false\n";
    }
    private static Path directory(Path path) throws IOException {
        try { Files.createDirectory(path); }
        catch (java.nio.file.FileAlreadyExistsException exists) { }
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Regular Android catalog directory required");
        return path;
    }
    private static void put(Path directory, String name, String text) throws IOException {
        Path file = directory.resolve(name);
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Regular generated launcher entry required");
            if (Files.size(file) < 4096 && new String(Files.readAllBytes(file), StandardCharsets.UTF_8).equals(text)) return;
        }
        Path temporary = Files.createTempFile(directory, ".entry-", ".tmp");
        try {
            Files.write(temporary, text.getBytes(StandardCharsets.UTF_8));
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    private static String digest(String value) throws IOException {
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder();
            for (byte b : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IOException(impossible); }
    }
    private AndroidAppCatalog() { }
}
