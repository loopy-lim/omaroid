package dev.loopy.desktop;

import android.content.Context;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Parse the complete original Lua with the actual installed compositor in a new public HOME. */
final class OmarchyOriginalConfigFixture {
    static JSONObject verify(Context context, OmarchyRuntimeCatalog catalog, Path directory,
                             String guest, List<String> base) throws Exception {
        Path root = ArchRootfsInstaller.installedVersion(context.getFilesDir().toPath(), catalog.spec);
        Path fixture = directory.resolve("original-config"); Files.createDirectory(fixture);
        String guestFixture = guest + "/original-config";
        List<String> environment = OmarchyShellFixture.prepare(root, fixture, guestFixture, "", "wayland-1", base);
        Path source = root.resolve("usr/share/omarchy/config/hypr");
        Path config = fixture.resolve("shell-home/.config/hypr");
        int copied = 0;
        try (java.util.stream.Stream<Path> files = Files.walk(source)) {
            for (Path file : files.collect(java.util.stream.Collectors.toList())) {
                Path destination = config.resolve(source.relativize(file));
                if (Files.isDirectory(file)) Files.createDirectories(destination);
                else if (Files.isRegularFile(file) && !Files.isSymbolicLink(file)) {
                    Files.copy(file, destination); copied++;
                } else throw new AssertionError("original public Hyprland config must contain regular files only");
            }
        }
        List<String> command = new ArrayList<>(environment);
        command.addAll(List.of("/usr/bin/Hyprland", "--verify-config", "--config",
            guestFixture + "/shell-home/.config/hypr/hyprland.lua"));
        RuntimeResult result;
        long started = android.os.SystemClock.elapsedRealtime();
        try (RuntimeSession session = new RuntimeSession(context, catalog)) { result = session.run(command, 60000); }
        JSONObject report = new JSONObject().put("copied_original_user_config_files", copied)
            .put("exit_code", result.exitCode).put("stdout", result.stdout).put("stderr", result.stderr)
            .put("timed_out", result.timedOut).put("truncated", result.truncated)
            .put("elapsed_ms", android.os.SystemClock.elapsedRealtime() - started)
            .put("original_default_modules_used", true).put("configuration_mode", "--verify-config")
            .put("configured_private_home", guestFixture + "/shell-home")
            .put("whole_original_session_tested", false);
        return report;
    }
    private OmarchyOriginalConfigFixture() { }
}
