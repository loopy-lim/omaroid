package dev.loopy.desktop;

import android.content.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Prepared original Omarchy session with verified GPU and bounded software recovery. */
final class OmarchyDesktopLaunch implements AutoCloseable {
    final RuntimeSession session;
    final Path runtime;
    final String token, guestRuntime;
    final List<String> environment;
    final boolean initializedTheme;
    private final Context context;
    private final Path audioDirectory;
    private volatile DesktopAudioPlayer audio;
    private boolean started;

    private OmarchyDesktopLaunch(Context context, RuntimeSession session, Path runtime, String token,
            List<String> environment, boolean initializedTheme, Path audioDirectory) {
        this.context = context.getApplicationContext(); this.audioDirectory = audioDirectory;
        this.session = session; this.runtime = runtime; this.token = token;
        guestRuntime = "/run/loopy/" + runtime.getFileName();
        this.environment = Collections.unmodifiableList(new ArrayList<>(environment));
        this.initializedTheme = initializedTheme;
    }

    static OmarchyDesktopLaunch prepare(Context context, OmarchyRuntimeCatalog catalog, String token) throws Exception {
        if (token == null || !token.matches("[A-Za-z0-9-]{1,64}"))
            throw new IllegalArgumentException("Current desktop session token required");
        RuntimeSession session = RuntimeSession.omarchy(context, catalog);
        try {
            Path root = session.prepare();
            for (String name : new String[]{"Hyprland", "start-hyprland", "quickshell", "dbus-run-session", "python", "bash",
                    "pipewire", "wireplumber", "pipewire-pulse", "pactl"}) {
                Path program = root.resolve("usr/bin/" + name);
                if (!Files.isRegularFile(program) || !Files.isExecutable(program))
                    throw new IOException("Installed Omarchy executable unavailable: " + name);
            }
            Path files = context.getFilesDir().toPath(), ipc = files.resolve("wayland");
            if (!Files.isDirectory(ipc, LinkOption.NOFOLLOW_LINKS)
                    || !ipc.toRealPath().equals(files.toRealPath().resolve("wayland")))
                throw new IOException("Owned desktop runtime directory required");
            // Keep Hyprland's Unix socket path within Linux's 108-byte bound.
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            StringBuilder name = new StringBuilder("o");
            for (int i = 0; i < 4; i++) name.append(String.format(java.util.Locale.ROOT, "%02x", hash[i] & 255));
            Path runtime = Files.createDirectory(ipc.resolve(name.toString()));
            Files.setPosixFilePermissions(runtime, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            Path logs = Files.createDirectory(runtime.resolve("logs"));
            Files.setPosixFilePermissions(logs, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            String guest = "/run/loopy/" + runtime.getFileName();
            List<String> environment = new ArrayList<>(List.of("/usr/bin/env", "HOME=/root",
                "XDG_RUNTIME_DIR=" + guest, "WAYLAND_DISPLAY=/run/loopy/wayland-0",
                "XDG_CONFIG_HOME=/root/.config", "XDG_CACHE_HOME=/root/.cache",
                "XDG_STATE_HOME=/root/.local/state", "XDG_DATA_HOME=/root/.local/share",
                "XDG_DATA_DIRS=/run/loopy/android-apps:/loopy-remote-client/usr/share:/usr/local/share:/usr/share",
                "XDG_CURRENT_DESKTOP=Hyprland", "XDG_SESSION_TYPE=wayland", "SHELL=/usr/bin/zsh",
                "OMARCHY_PATH=/usr/share/omarchy", "PATH=/usr/share/omarchy/bin:/usr/bin:/bin",
                "LOOPY_SESSION=" + token, "LOOPY_OMARCHY_LOG_DIR=" + guest + "/logs",
                "LOOPY_ANDROID_PID=" + android.os.Process.myPid(),
                "LOOPY_AUDIO_DIR=" + guest + "/audio", "PULSE_SERVER=unix:" + guest + "/pulse/native",
                "AQ_SHM_ONLY=1", "LIBGL_ALWAYS_SOFTWARE=1", "QT_QUICK_BACKEND=software",
                // Original Qt VCL works on Wayland; GTK's glycin loader requires unavailable namespaces here.
                "SAL_USE_VCLPLUGIN=qt6",
                "HYPRLAND_NO_SD_NOTIFY=1", "HYPRLAND_NO_SD_VARS=1"));
            Path theme = files.resolve("omarchy-home/.local/state/omarchy/current/theme");
            boolean initialize = !Files.exists(theme, LinkOption.NOFOLLOW_LINKS);
            if (initialize) {
                requireRegularParents(files.resolve("omarchy-home"), theme.getParent());
                List<String> command = new ArrayList<>(environment);
                command.addAll(List.of("OMARCHY_THEME_HEADLESS=1", "/usr/bin/bash",
                    "/usr/share/omarchy/bin/omarchy-theme-set", "Tokyo Night"));
                requireSuccess(session.run(command, 60000), "Original first theme preparation failed");
            }
            if (!Files.isRegularFile(theme.resolve("hyprland.lua")))
                throw new IOException("Existing Omarchy theme is incomplete; user settings preserved");
            List<String> verify = new ArrayList<>(environment);
            verify.addAll(List.of("/usr/bin/Hyprland", "--verify-config", "--config", OmarchySessionBridge.HYPRLAND_CONFIG));
            requireSuccess(session.run(verify, 30000), "Original Omarchy configuration failed preflight");
            Path audioDirectory = DesktopAudioFiles.prepare(runtime, guest, token);
            return new OmarchyDesktopLaunch(context, session, runtime, token, environment, initialize, audioDirectory);
        } catch (Exception | Error failure) {
            session.close();
            throw failure;
        }
    }

    private static void requireRegularParents(Path home, Path parent) throws IOException {
        Path current = home;
        for (Path part : home.relativize(parent)) {
            current = current.resolve(part);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Redirected theme state preserved; initialization refused");
            } else Files.createDirectory(current);
        }
    }

    private static void requireSuccess(RuntimeResult result, String message) throws IOException {
        if (result.exitCode != 0 || result.timedOut || result.truncated) throw new IOException(message);
    }

    RuntimeResult runPersistent() throws Exception { return runPersistent(null); }

    RuntimeResult runPersistent(NativeGraphicsServer graphics) throws Exception {
        synchronized (this) {
            if (started) throw new IllegalStateException("Prepared desktop already started");
            started = true;
        }
        List<String> command = OmarchyGraphics.select(session, environment, graphics == null ? "" : graphics.compositorSocket());
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Desktop startup cancelled");
        try {
            try { audio = DesktopAudioPlayer.start(context, audioDirectory, token); }
            catch (InterruptedException cancelled) { throw cancelled; }
            catch (Exception unavailable) {
                Files.write(audioDirectory.resolve("state.json"),
                    "{\"ready\":false,\"running\":false,\"reason\":\"android-output-unavailable\"}\n".getBytes(StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE_NEW);
                Files.setPosixFilePermissions(audioDirectory.resolve("state.json"),
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            }
            DesktopSessionService owner = DesktopSessionService.current();
            if (audio != null && owner != null) owner.bindMicrophone(token, audioDirectory);
            command.addAll(List.of("/usr/bin/dbus-run-session", "--"));
            if (audio != null) command.addAll(List.of("/usr/bin/python", "-B", OmarchySessionBridge.GUEST + "/audio_services.py", "--"));
            command.addAll(List.of("/usr/bin/start-hyprland", "--no-nixgl", "--path", "/usr/bin/Hyprland", "--", "--config", OmarchySessionBridge.HYPRLAND_CONFIG));
            return session.runPersistent(command);
        } finally {
            unbindMicrophone();
            DesktopAudioPlayer current = audio;
            if (current != null) { current.close(); audio = null; }
        }
    }

    @Override public void close() {
        unbindMicrophone();
        session.close();
        DesktopAudioPlayer current = audio;
        if (current != null) { current.close(); audio = null; }
    }

    private void unbindMicrophone() {
        DesktopSessionService owner = DesktopSessionService.current();
        if (owner != null) owner.unbindMicrophone(token);
    }
}
