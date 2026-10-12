package dev.loopy.desktop;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;

/** Preserve the original shell/config; publish Android transport and final tablet input. */
final class OmarchySessionBridge {
    private static final String ORIGINAL = "484f3af00ee3d13b8f4e33b118d9b7355c72d254a631fc740a160f5f1d140cff";
    private static final String JOURNAL = "systemd-cat -t omarchy-shell -- quickshell";
    static final String GUEST = "/usr/share/loopy/omarchy-bridge";
    static final String HYPRLAND_CONFIG = GUEST + "/hyprland.lua";

    static synchronized Path prepare(Context context, Path root) throws IOException {
        Path source = root.resolve("usr/share/omarchy/bin/omarchy-launch-shell");
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                || !source.toRealPath().equals(root.toRealPath().resolve("usr/share/omarchy/bin/omarchy-launch-shell")))
            throw new IOException("Regular original Omarchy shell supervisor required");
        byte[] original;
        try (InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) { original = bounded(input); }
        if (!hash(original).equals(ORIGINAL)) throw new IOException("Pinned Omarchy shell supervisor preimage differs");
        String text = new String(original, StandardCharsets.UTF_8);
        if (text.indexOf(JOURNAL) < 0 || text.indexOf(JOURNAL) != text.lastIndexOf(JOURNAL))
            throw new IOException("Unique original journal transport required");
        byte[] logger;
        try (InputStream input = context.getAssets().open("omarchy-bridge/log_capture.py")) { logger = bounded(input); }
        byte[] tabletInput;
        try (InputStream input = context.getAssets().open("omarchy-bridge/tablet-input.lua")) { tabletInput = bounded(input); }
        byte[] config = ("dofile('/root/.config/hypr/hyprland.lua')\n"
            + "dofile('" + GUEST + "/tablet-input.lua')\n"
            + "if os.getenv('LOOPY_SESSION') then\n"
            + "  hl.on('hyprland.start',function() hl.exec_cmd('/usr/bin/python -B " + GUEST + "/session_actions.py') end)\n"
            + "end\n").getBytes(StandardCharsets.UTF_8);
        byte[] launcher = text.replace(JOURNAL, "/usr/bin/python " + GUEST + "/log_capture.py -- quickshell")
            .replace("# omarchy:summary=Launch the Omarchy shell with its log kept in the journal",
                "# omarchy:summary=Launch the Omarchy shell with a bounded Android-owned file log")
            .getBytes(StandardCharsets.UTF_8);
        java.util.Map<String, byte[]> artifacts = new java.util.LinkedHashMap<>();
        artifacts.put("omarchy-launch-shell", launcher); artifacts.put("log_capture.py", logger);
        artifacts.put("tablet-input.lua", tabletInput); artifacts.put("hyprland.lua", config);
        for (String name : new String[]{"hyprland_actions.py", "session_actions.py", "mac_commands.py", "loopy_chords.py",
                "loopy_input.py", "loopy_ime.py", "loopy_input_trace.py", "input-sources.json", "omarchy_clipboard.py", "wayland_clipboard.py",
                "audio_services.py", "audio_control.py", "microphone_source.py", "gpu_probe.py", "remote_bridge.py", "remote_connections.py", "remote_desktop.py",
                "inside_window.py", "inside_wire.py", "inside_input.py", "inside_uri.py", "browser_state.py", "browser_launch.py", "browser_inside_route.py", "browser_desktop_launch.py"})
            try (InputStream input = context.getAssets().open("omarchy-bridge/" + name)) { artifacts.put(name, bounded(input)); }
        artifacts.putAll(OmarchyAppLaunchFiles.artifacts(context, root));
        artifacts.putAll(OmarchyShellStartup.artifacts(context, root));
        artifacts.putAll(OmarchyFirstRun.artifacts(context, root));
        ByteArrayOutputStream version = new ByteArrayOutputStream();
        for (byte[] bytes : artifacts.values()) version.write(bytes);
        Path files = context.getFilesDir().toPath();
        if (!Files.isDirectory(files, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Owned app data directory required");
        Path directory = files.resolve("omarchy-shell-bridge-" + hash(version.toByteArray()).substring(0, 16));
        boolean created;
        try { Files.createDirectory(directory); created = true; }
        catch (java.nio.file.FileAlreadyExistsException existing) { created = false; }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Regular Omarchy bridge directory required");
        if (created) {
            Files.setPosixFilePermissions(directory, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            for (java.util.Map.Entry<String, byte[]> artifact : artifacts.entrySet()) {
                Files.write(directory.resolve(artifact.getKey()), artifact.getValue(), StandardOpenOption.CREATE_NEW);
                Files.setPosixFilePermissions(directory.resolve(artifact.getKey()), permissions(artifact.getKey()));
            }
        }
        for (java.util.Map.Entry<String, byte[]> artifact : artifacts.entrySet())
            verify(directory.resolve(artifact.getKey()), artifact.getValue());
        return directory;
    }

    private static void verify(Path path, byte[] expected) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) != expected.length)
            throw new IOException("Existing Omarchy bridge file is not regular complete data");
        if (!Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).equals(permissions(path.getFileName().toString())))
            throw new IOException("Existing Omarchy bridge permissions differ");
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            if (!MessageDigest.isEqual(expected, bounded(input))) throw new IOException("Existing Omarchy bridge file differs");
        }
    }
    private static java.util.Set<java.nio.file.attribute.PosixFilePermission> permissions(String name) {
        return java.nio.file.attribute.PosixFilePermissions.fromString(
            name.equals("omarchy-launch-shell") || OmarchyAppLaunchFiles.executable(name) ? "rwx------" : "rw-------");
    }
    static byte[] bounded(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(); byte[] buffer = new byte[4096]; int count;
        while ((count = input.read(buffer)) != -1) {
            if (count == 0 || count > 262144 - output.size()) throw new IOException("Omarchy bridge byte budget");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }
    static String hash(byte[] bytes) throws IOException {
        try {
            StringBuilder value = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes))
                value.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return value.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IOException(impossible); }
    }
    private OmarchySessionBridge() { }
}
