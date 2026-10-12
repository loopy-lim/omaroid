package dev.loopy.desktop;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real installed Hyprland/foot → native Android Wayland/EGL/Surface, in ordinary app context. */
public final class OmarchyHyprlandProbe extends Instrumentation {
    private final List<String> checks = new ArrayList<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private RuntimeSession compositor, terminal;
    private OmarchyDesktopLaunch launch;
    private Future<RuntimeResult> compositorResult, terminalResult;
    private OmarchySurfaceFixture activity;
    private Path ipc, caseDirectory;
    private String guestCase, sessionToken;
    private Path controlAutostart;
    private byte[] controlPreimage, controlInstalled;
    private boolean hostStarted, originalSession, semanticActions, editingActions, nativeCandidate;
    private String probeId;
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments); probeId = arguments.getString("probe_id");
        originalSession = "true".equals(arguments.getString("original_session"));
        semanticActions = "true".equals(arguments.getString("semantic_actions"));
        editingActions = "true".equals(arguments.getString("editing_actions"));
        nativeCandidate = "true".equals(arguments.getString("native_candidate"));
        start();
    }
    @Override public void onStart() {
        Context context = getTargetContext(); JSONObject report = new JSONObject(); Bundle result = new Bundle();
        try {
            report.put("probe_id", probeId).put("app_uid", Process.myUid()).put("pid", Process.myPid())
                .put("selinux", Files.readString(Path.of("/proc/self/attr/current")).trim());
            require(!semanticActions || originalSession, "semantic worker requires the actual original configuration");
            require(!editingActions || semanticActions, "editing requires the actual production semantic worker");
            require(!nativeCandidate || editingActions, "candidate compositor requires original editing comparison");
            require(Process.myUid() >= 10000 && Process.myUid() != 2000, "ordinary app UID");
            OmarchyRuntimeCatalog catalog = OmarchyRuntimeCatalog.read(context.getAssets().open("omarchy-runtime.properties"));
            require(ArchRootfsInstaller.installedVersion(context.getFilesDir().toPath(), catalog.spec) != null,
                "complete installed Arch image required");
            ipc = context.getFilesDir().toPath().resolve("wayland"); Files.createDirectories(ipc);
            // Hyprland appends its full instance signature and .socket2.sock:
            // keep the guest path within sockaddr_un, including 10-digit random IDs.
            String name = (originalSession ? "o" : "g") + java.util.UUID.randomUUID().toString().substring(0, 8);
            sessionToken = name + "-actions";
            if (originalSession) {
                progress(context, "production-original-launch-preflight");
                launch = OmarchyDesktopLaunch.prepare(context, catalog, sessionToken);
                caseDirectory = launch.runtime; guestCase = launch.guestRuntime;
                report.put("production_original_launch", !nativeCandidate).put("production_theme_initialized", launch.initializedTheme)
                    .put("production_original_preparation", true).put("candidate_compositor_override", nativeCandidate);
            } else {
                caseDirectory = ipc.resolve(name); Files.createDirectory(caseDirectory); guestCase = "/run/loopy/" + name;
            }
            report.put("case_directory", caseDirectory.toString());
            if (nativeCandidate) {
                Path binary = caseDirectory.resolve("Hyprland-output-orientation");
                try (java.io.InputStream source = context.getAssets().open("Hyprland-output-orientation")) {
                    Files.copy(source, binary);
                }
                byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(binary));
                StringBuilder encoded = new StringBuilder();
                for (byte value : digest) encoded.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
                String hash = encoded.toString();
                require(hash.equals("4491b2dbc8c6e15596ec05c4fbcefbaa2d97814e616dc619dd24be8be9662b92"), "exact owned candidate compositor bytes");
                Files.setPosixFilePermissions(binary, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
                report.put("candidate_compositor_sha256", hash);
            }
            for (String directory : List.of("config", "cache", "state", "data")) Files.createDirectory(caseDirectory.resolve(directory));
            try (java.io.InputStream source = context.getAssets().open("control-worker.py")) {
                Files.copy(source, caseDirectory.resolve("control-worker.py"));
            }
            Files.writeString(caseDirectory.resolve("hyprland.lua"),
                (originalSession ? "dofile('" + OmarchySessionBridge.HYPRLAND_CONFIG + "')\n"
                    + "hl.monitor({output='',mode='preferred',position='auto',scale=1})\n" : "")
                +
                "hl.config({debug={disable_logs=false,enable_stdout_logs=true}})\n"
                + "hl.on('hyprland.start',function() hl.exec_cmd('/usr/bin/python " + guestCase
                + "/control-worker.py >" + guestCase + "/control-worker.log 2>&1') end)\n"
                + (originalSession ? "" : "for i=1,10 do local k=i%10; hl.unbind('SUPER + '..k); hl.unbind('SUPER + SHIFT + '..k); "
                + "hl.bind('SUPER + '..k,hl.dsp.focus({workspace=i})); "
                + "hl.bind('SUPER + SHIFT + '..k,hl.dsp.window.move({workspace=i,follow=false})); end\n"));
            Files.writeString(caseDirectory.resolve("foot.ini"), "[main]\nfont=monospace:size=14\n"
                + "[colors-dark]\nbackground=001122\nforeground=ffffff\n");
            JSONObject portableProfile = OmarchyPortableProfileFixture.verify(context, catalog, caseDirectory, guestCase);
            report.put("portable_zsh_startup", portableProfile);
            require(portableProfile.getInt("exit_code") == 0 && !portableProfile.getBoolean("timed_out")
                && portableProfile.getString("stdout").contains("LOOPY_PORTABLE_ZSH_READY"),
                "actual interactive Arch zsh retains portable editor, aliases, fzf and prompt profile");
            JSONObject originalConfig = OmarchyOriginalConfigFixture.verify(context, catalog, caseDirectory, guestCase, environment());
            report.put("original_hyprland_config_parse", originalConfig);
            require(originalConfig.getInt("exit_code") == 0 && !originalConfig.getBoolean("timed_out"),
                "actual Hyprland verifies original complete Lua in isolated public HOME");
            checks.add("actual installed Hyprland parses complete original Lua without starting original services");
            if (originalSession) {
                try (RuntimeSession session = new RuntimeSession(context, catalog)) {
                    RuntimeResult journal = session.run(List.of("/usr/bin/systemd-cat", "-t", "loopy-owned-journal-check",
                        "--", "/usr/bin/true"), 10000);
                    report.put("original_journal_transport", runtimeReport(journal));
                    require(journal.exitCode != 0 && !journal.timedOut, "actual unavailable Android journal transport reproduced");
                }
            }
            try (RuntimeSession query = originalSession ? RuntimeSession.omarchy(context, catalog) : new RuntimeSession(context, catalog)) {
                RuntimeResult account = query.run(List.of("/usr/bin/getent", "passwd", Integer.toString(Process.myUid())), 10000);
                report.put("actual_uid_account", runtimeReport(account));
                require(account.exitCode == 0 && !account.timedOut && account.stdout.contains(":" + Process.myUid() + ":"),
                    "actual Android UID has a real Arch libc account record");
                RuntimeResult bus = query.run(List.of("/usr/bin/dbus-run-session", "--", "/usr/bin/dbus-send", "--session",
                    "--print-reply", "--dest=org.freedesktop.DBus", "/", "org.freedesktop.DBus.ListNames"), 15000);
                report.put("actual_session_dbus", runtimeReport(bus));
                require(bus.exitCode == 0 && !bus.timedOut && bus.stdout.contains("org.freedesktop.DBus"),
                    "real same-UID session D-Bus authentication and ListNames");
                RuntimeResult version = query.run(List.of("/usr/bin/Hyprland", "--version-json"), 15000);
                report.put("hyprland_version", runtimeReport(version));
                require(version.exitCode == 0 && !version.timedOut, "actual installed Hyprland binary runs");
                List<String> verify = environment();
                verify.addAll(List.of("/usr/bin/Hyprland", "--verify-config", "--config", guestCase + "/hyprland.lua"));
                RuntimeResult configuration = query.run(verify, 15000);
                report.put("hyprland_config", runtimeReport(configuration));
                require(configuration.exitCode == 0 && !configuration.timedOut, "actual Hyprland verifies fixture Lua before startup");
            }
            require("stopped".equals(NativeBridge.diagnostics()), "cold owned Android native host");
            activity = (OmarchySurfaceFixture)startActivitySync(new Intent(context, OmarchySurfaceFixture.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            require(activity.created.await(10, TimeUnit.SECONDS), "actual fixture Surface created");
            runOnMainSync(() -> hostStarted = NativeBridge.start(activity.surface.getHolder().getSurface(), ipc.resolve("wayland-0").toString()));
            require(hostStarted && NativeBridge.surfaceToken() != 0, "native Android Wayland host attached");
            checks.add("real native host starts attached to actual Android Surface");
            if (launch != null) {
                installControlHook(context);
                List<String> verify = environment();
                verify.addAll(List.of("/usr/bin/Hyprland", "--verify-config", "--config", OmarchySessionBridge.HYPRLAND_CONFIG));
                RuntimeResult checked = launch.session.run(verify, 30000);
                report.put("production_config_with_observation_hook", runtimeReport(checked));
                require(checked.exitCode == 0 && !checked.timedOut, "real product config verifies with the owned observation hook");
                compositor = launch.session;
                if (nativeCandidate) {
                    List<String> command = environment();
                    command.addAll(List.of("/usr/bin/dbus-run-session", "--", guestCase + "/Hyprland-output-orientation",
                        "--config", OmarchySessionBridge.HYPRLAND_CONFIG));
                    compositorResult = workers.submit(() -> compositor.runPersistent(command));
                } else compositorResult = workers.submit(launch::runPersistent);
            } else {
                compositor = new RuntimeSession(context, catalog);
                List<String> environment = environment();
                environment.addAll(List.of("/usr/bin/bash", "-c", "exec /usr/bin/Hyprland --config " + guestCase
                    + "/hyprland.lua >" + guestCase + "/hyprland.log 2>&1"));
                compositorResult = workers.submit(() -> compositor.runPersistent(environment));
            }
            Path inner = null;
            long until = android.os.SystemClock.elapsedRealtime() + 30000;
            while ((inner = innerSocket()) == null && !compositorResult.isDone() && android.os.SystemClock.elapsedRealtime() < until) {
                progress(context, "hyprland-starting"); Thread.sleep(100);
            }
            report.put("hyprland_log", log("hyprland.log"));
            if (compositorResult.isDone()) report.put("hyprland_terminal", runtimeReport(compositorResult.get()));
            require(inner != null && !compositorResult.isDone(), "actual Hyprland inner Wayland socket ready");
            String innerDisplay = inner.getFileName().toString(); report.put("inner_wayland_display", innerDisplay);
            checks.add("genuine installed Hyprland creates its own inner Wayland socket");
            report.put("complete_original_configuration_running", originalSession);
            terminal = originalSession ? RuntimeSession.omarchy(context, catalog) : new RuntimeSession(context, catalog);
            List<String> terminalCommand = environment(); terminalCommand.add("WAYLAND_DISPLAY=" + innerDisplay);
            terminalCommand.addAll(List.of("/usr/bin/bash", "-c", "exec /usr/bin/foot --config " + guestCase
                + "/foot.ini --app-id loopy-owned-omarchy --title 'Loopy owned Omarchy' /usr/bin/bash -c "
                + "'printf \"LOOPY_OMARCHY_ANDROID\\n\\033[?1000h\\033[?1006h\"; IFS= read -r text; "
                + "printf \"%s\" \"$text\" > \"$1\"; printf \"\\033[?1000l\\033[?1006l\"; IFS= read -r waiting; "
                + "printf \"%s\" \"$waiting\" > \"$2\"; IFS= read -r third; printf \"%s\" \"$third\" > \"$3\"' fixture " + guestCase
                + "/input.txt " + guestCase + "/after-shell.txt " + guestCase + "/post-text.txt >" + guestCase + "/foot.log 2>&1"));
            terminalResult = workers.submit(() -> terminal.runPersistent(terminalCommand));
            JSONObject pixels = new JSONObject(); until = android.os.SystemClock.elapsedRealtime() + 30000;
            while (android.os.SystemClock.elapsedRealtime() < until && !terminalResult.isDone() && !compositorResult.isDone()) {
                pixels = OmarchySurfaceWitness.read(activity.surface.getHolder().getSurface());
                if (pixels.optInt("terminal_background_samples") >= 100 && pixels.optInt("terminal_text_samples") > 0) break;
                progress(context, "waiting-for-real-foot-pixels"); Thread.sleep(100);
            }
            report.put("surface_pixels", pixels).put("native_frames", NativeBridge.frameCount());
            report.put("native_diagnostics", NativeBridge.diagnostics()).put("foot_log", log("foot.log"));
            require(pixels.optInt("terminal_background_samples") >= 100 && pixels.optInt("terminal_text_samples") > 0,
                "actual foot pixels reach Android Surface");
            checks.add("actual Hyprland and foot pixels sampled from Android Surface via PixelCopy");
            OmarchyControlFixture control = new OmarchyControlFixture(context, catalog, caseDirectory, guestCase);
            report.put("actual_guest_command_timings", control.timings());
            report.put("hyprland_instance", control.signature());
            report.put("synthetic_android_mechanical_click", OmarchyPointerFixture.click());
            JSONObject active = new JSONObject(control.control(true, "activewindow"));
            report.put("active_window_before_input", active).put("cursor_before_input", control.control(true, "cursorpos"));
            require("loopy-owned-omarchy".equals(active.optString("class")), "actual owned foot has keyboard focus after click");
            for (int key : new int[]{38, 24, 24, 25, 21, 28}) { NativeBridge.key(key, true); NativeBridge.key(key, false); }
            String input = terminalOutput("input.txt", report);
            report.put("synthetic_terminal_input", input);
            require(input.endsWith("loopy"), "actual synthetic key input passes Android host, Hyprland and foot");
            require(input.matches("\u001b\\[<0;[0-9]+;[0-9]+M\u001b\\[<0;[0-9]+;[0-9]+mloopy"),
                "exactly one Android synthetic mechanical left press and release reaches terminal");
            checks.add("synthetic left button and text traverse actual native Wayland/Hyprland/foot chain");
            progress(context, "checking-real-workspace-key-events");
            if (editingActions) {
                checks.add("earlier graphics-28 numeric route retained separately; this run focuses on new editing and text capabilities");
            } else if (semanticActions) {
                progress(context, "checking-production-keyboard-semantic-actions");
                report.put("semantic_actions", OmarchySemanticFixture.verify(context, ipc,
                    sessionToken, control));
                checks.add("actual Android KeyboardRouter and production job queue switch all ten workspaces and move silently");
            } else {
                report.put("workspace_keys", control.workspaces());
                checks.add("all ten synthetic Meta workspace switches and Meta+Shift moves without following");
            }
            List<String> shellEnvironment;
            if (originalSession) {
                shellEnvironment = environment();
                shellEnvironment.addAll(List.of("HYPRLAND_INSTANCE_SIGNATURE=" + control.signature(), "WAYLAND_DISPLAY=" + innerDisplay));
            } else shellEnvironment = OmarchyShellFixture.prepare(
                ArchRootfsInstaller.installedVersion(context.getFilesDir().toPath(), catalog.spec),
                caseDirectory, guestCase, control.signature(), innerDisplay, environment());
            progress(context, "starting-original-quickshell");
            long framesBeforeShell = NativeBridge.frameCount();
            if (!originalSession) report.put("shell_pid", control.spawn(OmarchyShellFixture.launch(shellEnvironment, guestCase)));
            report.put("shell_uses_original_autostart_and_supervisor", originalSession);
            JSONObject shellWitness = new JSONObject(); report.put("original_shell", shellWitness);
            OmarchyShellFixture.verify(control, shellEnvironment, shellWitness);
            require(NativeBridge.frameCount() > framesBeforeShell, "actual original Qt shell causes new Android Surface frames");
            report.put("native_frames_after_shell", NativeBridge.frameCount());
            NativeBridge.pointer(320, 180, 272, true, 0); NativeBridge.pointer(320, 180, 272, false, 0);
            for (int key : new int[]{38, 24, 24, 25, 21, 28}) { NativeBridge.key(key, true); NativeBridge.key(key, false); }
            String afterShell = terminalOutput("after-shell.txt", report);
            require(afterShell.equals("loopy"), "original menu and OSD return keyboard/pointer focus to foot");
            report.put("input_after_shell_popups_closed", true);
            checks.add("original Quickshell IPC, all 38 registrations, bar/menu/OSD layers and input return");
            if (editingActions) {
                progress(context, "checking-production-qt-editing-and-unicode");
                if (nativeCandidate) {
                    JSONObject witness = new JSONObject(); report.put("candidate_android_output_orientation", witness);
                    OmarchyOrientationFixture.verify(context, caseDirectory, guestCase, shellEnvironment, control,
                        activity.surface.getHolder().getSurface(), witness);
                }
                JSONObject editingWitness = new JSONObject(); report.put("editing_actions", editingWitness);
                try {
                    OmarchyEditingFixture.verify(context, ipc, caseDirectory, guestCase,
                        sessionToken, control, shellEnvironment, activity.surface.getHolder().getSurface(), nativeCandidate, editingWitness);
                } finally { report.put("editing_client_log", editingLog()); }
                for (int key : new int[]{49, 30, 20, 23, 47, 18, 24, 37, 28}) { NativeBridge.key(key, true); NativeBridge.key(key, false); }
                String postText = terminalOutput("post-text.txt", report);
                require(postText.equals("nativeok"), "native keyboard resumes its original keymap after Unicode/clipboard editing");
                report.put("native_keyboard_after_unicode", postText);
                checks.add("actual Qt clipboard/editing/Unicode changes and native keyboard keymap restoration");
            }
            require(Files.readString(context.getFilesDir().toPath().resolve("linux-home/keep-user-profile"))
                .equals("KEEP_EXISTING_PUBLIC_PROFILE"), "existing HOME remains preserved");
            report.put("status", "passed");
        } catch (Throwable failure) {
            put(report, "status", "failed"); put(report, "error", failure.toString());
            java.io.StringWriter trace = new java.io.StringWriter(); failure.printStackTrace(new java.io.PrintWriter(trace)); put(report, "trace", trace.toString());
        } finally {
            try {
                if (terminal != null) terminal.close(); if (compositor != null) compositor.close();
                if (launch != null) launch.close();
                if (terminalResult != null) report.put("terminal_result", runtimeReport(terminalResult.get(8, TimeUnit.SECONDS)));
                if (compositorResult != null) report.put("compositor_result", runtimeReport(compositorResult.get(8, TimeUnit.SECONDS)));
                if (caseDirectory != null) report.put("hyprland_log", log("hyprland.log")).put("foot_log", log("foot.log"))
                    .put("quickshell_log", log("quickshell.log")).put("control_worker_log", log("control-worker.log"));
                if (originalSession) report.put("bounded_original_shell_log", log("logs/omarchy-shell.log"));
            } catch (Throwable failure) { put(report, "cleanup_error", failure.toString()); put(report, "status", "failed"); }
            try { restoreControlHook(); put(report, "owned_autostart_restored", true); }
            catch (Throwable failure) { put(report, "autostart_restore_error", failure.toString()); put(report, "status", "failed"); }
            workers.shutdownNow();
            if (hostStarted) NativeBridge.stop();
            if (activity != null) runOnMainSync(activity::finish);
        }
        try {
            report.put("checks", new JSONArray(checks)).put("whole_omarchy_runtime", false).put("physical_device", false)
                .put("hardware_gpu", false).put("full_image", true).put("native_host_after", NativeBridge.diagnostics());
            Files.writeString(context.getFilesDir().toPath().resolve("hyprland-graphics-report.json"), report.toString(2));
        } catch (Throwable failure) { result.putString("write_error", failure.toString()); }
        result.putString("report", report.toString());
        finish("passed".equals(report.optString("status")) ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
    private List<String> environment() {
        if (launch != null) return new ArrayList<>(launch.environment);
        List<String> result = new ArrayList<>(List.of("/usr/bin/env", "XDG_RUNTIME_DIR=" + guestCase,
            "WAYLAND_DISPLAY=/run/loopy/wayland-0", "AQ_SHM_ONLY=1", "LIBGL_ALWAYS_SOFTWARE=1",
            "HYPRLAND_NO_SD_NOTIFY=1", "HYPRLAND_NO_SD_VARS=1", "XDG_CONFIG_HOME=" + guestCase + "/config",
            "XDG_CACHE_HOME=" + guestCase + "/cache", "XDG_STATE_HOME=" + guestCase + "/state", "XDG_DATA_HOME=" + guestCase + "/data"));
        if (originalSession) result.addAll(List.of("HOME=/root", "XDG_CONFIG_HOME=/root/.config", "XDG_CACHE_HOME=/root/.cache",
            "XDG_STATE_HOME=/root/.local/state", "XDG_DATA_HOME=/root/.local/share", "OMARCHY_PATH=/usr/share/omarchy",
            "PATH=/usr/share/omarchy/bin:/usr/bin:/bin", "QT_QUICK_BACKEND=software", "LOOPY_OMARCHY_LOG_DIR=" + guestCase + "/logs"));
        if (semanticActions) result.add("LOOPY_SESSION=" + sessionToken);
        return result;
    }
    private void installControlHook(Context context) throws Exception {
        Path home = context.getFilesDir().toPath().resolve("omarchy-home");
        controlAutostart = home.resolve(".config/hypr/autostart.lua");
        require(Files.isRegularFile(controlAutostart, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            && controlAutostart.toRealPath().equals(home.toRealPath().resolve(".config/hypr/autostart.lua"))
            && Files.size(controlAutostart) <= 262144, "regular bounded owned public autostart required");
        controlPreimage = Files.readAllBytes(controlAutostart);
        String hook = "\nhl.on('hyprland.start',function() hl.exec_cmd('/usr/bin/python " + guestCase
            + "/control-worker.py >" + guestCase + "/control-worker.log 2>&1') end)\n";
        controlInstalled = (new String(controlPreimage, java.nio.charset.StandardCharsets.UTF_8) + hook)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(controlAutostart, controlInstalled);
    }
    private void restoreControlHook() throws Exception {
        if (controlPreimage == null) return;
        require(Files.isRegularFile(controlAutostart, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            && java.util.Arrays.equals(Files.readAllBytes(controlAutostart), controlInstalled),
            "owned observation hook must remain unchanged before restoration");
        Files.write(controlAutostart, controlPreimage);
        require(java.util.Arrays.equals(Files.readAllBytes(controlAutostart), controlPreimage), "exact autostart bytes restored");
    }
    private Path innerSocket() throws Exception {
        List<Path> sockets = new ArrayList<>();
        try (java.util.stream.Stream<Path> paths = Files.list(caseDirectory)) {
            for (Path path : paths.collect(java.util.stream.Collectors.toList())) {
                if (path.getFileName().toString().matches("wayland-[0-9]+")
                        && Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class).isOther()) sockets.add(path);
            }
        }
        require(sockets.size() <= 1, "only one inner socket in fresh owned session directory");
        return sockets.isEmpty() ? null : sockets.get(0);
    }
    private String log(String name) throws Exception {
        if (caseDirectory == null || !Files.isRegularFile(caseDirectory.resolve(name))) return "";
        try (java.io.InputStream input = Files.newInputStream(caseDirectory.resolve(name))) {
            return new String(input.readNBytes(262144), java.nio.charset.StandardCharsets.UTF_8);
        }
    }
    private String editingLog() throws Exception {
        Path directory = caseDirectory.resolve("quickshell/by-id");
        if (!Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return "";
        try (java.util.stream.Stream<Path> paths = Files.list(directory)) {
            for (Path path : paths.limit(64).collect(java.util.stream.Collectors.toList())) {
                Path file = path.resolve("log.log");
                if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                try (java.io.InputStream input = Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    String text = new String(input.readNBytes(16384), java.nio.charset.StandardCharsets.UTF_8);
                    if (text.contains(guestCase + "/editing/shell.qml")) return text;
                }
            }
        }
        return "";
    }
    private String terminalOutput(String name, JSONObject report) throws Exception {
        Path path = caseDirectory.resolve(name);
        long started = android.os.SystemClock.elapsedRealtime();
        String value = ""; int incomplete = 0;
        // Shell redirection creates the file before printf writes it. Existence
        // alone is not a completed terminal observation; never resend the input.
        while (android.os.SystemClock.elapsedRealtime() - started < 10000) {
            if (Files.isRegularFile(path)) {
                require(Files.size(path) <= 32768, "bounded public terminal observation");
                value = Files.readString(path);
                if (value.endsWith("loopy")) break;
                incomplete++;
            }
            Thread.sleep(20);
        }
        report.put(name + "_observation", new JSONObject().put("elapsed_ms", android.os.SystemClock.elapsedRealtime() - started)
            .put("incomplete_reads", incomplete).put("input_resent", false));
        return value;
    }
    private void progress(Context context, String state) throws Exception {
        Files.writeString(context.getFilesDir().toPath().resolve("hyprland-graphics-progress.json"),
            new JSONObject().put("probe_id", probeId).put("state", state).put("app_uid", Process.myUid()).put("pid", Process.myPid())
                .put("native_frames", NativeBridge.frameCount()).put("native_diagnostics", NativeBridge.diagnostics()).toString());
    }
    private static JSONObject runtimeReport(RuntimeResult value) throws Exception {
        return new JSONObject().put("exit_code", value.exitCode).put("stdout", value.stdout).put("stderr", value.stderr)
            .put("timed_out", value.timedOut).put("truncated", value.truncated);
    }
    private static void put(JSONObject report, String key, Object value) {
        try { report.put(key, value); } catch (org.json.JSONException impossible) { throw new AssertionError(impossible); }
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
