package dev.loopy.desktop;

import android.content.Context;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The original launcher/player are real; only graphics, native services and guest spawn are replaced. */
class OmarchyRuntimeCatalog { }
class NativeGraphicsServer { String compositorSocket() { return ""; } }
class OmarchySessionBridge {
    static final String GUEST = "/usr/share/loopy/omarchy-bridge", HYPRLAND_CONFIG = GUEST + "/hyprland.lua";
}
class OmarchyGraphics {
    static List<String> select(RuntimeSession session, List<String> environment, String socket) {
        return new ArrayList<>(environment);
    }
}
class DesktopSessionService {
    static final DesktopSessionService INSTANCE = new DesktopSessionService();
    static volatile String activeToken = "";
    static volatile int bindings, releases;
    static DesktopSessionService current() { return INSTANCE; }
    public String desktopToken() { return activeToken; }
    public boolean running() { return !activeToken.isEmpty(); }
    public boolean stopping() { return false; }
    public void bindMicrophone(String token, Path directory) {
        if (!token.equals(activeToken)) throw new AssertionError("Foreign microphone binding");
        bindings++;
    }
    public void unbindMicrophone(String token) { releases++; }
}
class RuntimeSession implements AutoCloseable {
    final Path scope;
    volatile java.lang.Process desktop;
    volatile int starts, closes;
    volatile List<String> command;
    RuntimeSession(Path scope) { this.scope = scope; }
    static RuntimeSession omarchy(Context context, OmarchyRuntimeCatalog catalog) {
        return new RuntimeSession(context.getFilesDir().toPath());
    }
    Path prepare() { return scope; }
    RuntimeResult run(List<String> command, long timeout) { return new RuntimeResult(0, "", "", false, false); }
    RuntimeResult runPersistent(List<String> values) throws Exception {
        command = List.copyOf(values); starts++;
        Files.write(scope.resolve("guest-command"), command);
        ProcessBuilder builder = command.contains(OmarchySessionBridge.GUEST + "/audio_services.py")
            ? new ProcessBuilder(System.getProperty("audio.retry.python"), scope.resolve("supervisor.py").toString(), scope.toString())
            : new ProcessBuilder("/bin/sh", scope.resolve("desktop.sh").toString(), scope.toString());
        builder.environment().put("OWNED_AUDIO_TEST_SCOPE", scope.toString());
        builder.environment().put("LOOPY_SESSION", DesktopSessionService.activeToken);
        builder.environment().put("HOME", "PRESERVED_AUDIO_HOME");
        builder.environment().put("XDG_CONFIG_HOME", "PRESERVED_AUDIO_CONFIG");
        desktop = builder.start();
        try {
            int code = desktop.waitFor();
            return new RuntimeResult(code, "", "", false, false);
        } finally {
            if (desktop.isAlive()) { desktop.destroy(); desktop.waitFor(); }
        }
    }
    public void close() {
        closes++;
        if (desktop != null && desktop.isAlive()) {
            desktop.destroy();
            try { desktop.waitFor(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
    }
}
