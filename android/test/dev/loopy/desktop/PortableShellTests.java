package dev.loopy.desktop;

import android.app.Instrumentation;
import android.os.SystemClock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real prepared shell and natural Foot input; no tracing of a user's rc/history. */
final class PortableShellTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    PortableShellTests(Instrumentation runner) { this.runner = runner; }

    void portableShellStartsWithNativePreparedCache() throws Exception {
        Path ipc = runner.getTargetContext().getFilesDir().toPath().resolve("wayland");
        Files.createDirectories(ipc);
        Path home = Files.createTempDirectory(ipc, "public-shell-");
        String guest = "/run/loopy/" + home.getFileName();
        Path profile = RuntimeProfile.prepareAlpine(runner.getTargetContext());
        require(HomeCompletionCache.seed(home, profile, "alpine", "5.9"), "fresh HOME was not seeded");
        TextFiles.writeString(home.resolve(".zshrc"), "source /usr/share/loopy/native-shell/full.zsh\n");
        JSONArray samples = new JSONArray();
        try (RuntimeSession runtime = new RuntimeSession(runner.getTargetContext())) {
            runtime.prepare();
            for (int run = 0; run < 2; run++) {
                long start = SystemClock.elapsedRealtime();
                RuntimeResult result = runtime.run(Arrays.asList("/usr/bin/env", "HOME=" + guest, "ZDOTDIR=" + guest,
                    "XDG_CACHE_HOME=" + guest + "/.cache", "XDG_STATE_HOME=" + guest + "/.local/state",
                    "XDG_CONFIG_HOME=" + guest + "/.config", "XDG_DATA_HOME=" + guest + "/.local/share",
                    "/bin/zsh", "-ic", "[[ $ZSH_VERSION == 5.9 && $EDITOR == nvim && ${aliases[vi]} == nvim ]] && "
                    + "(( $+functions[_fzf_compgen_path] && $+functions[p10k] )) && print LOOPY_PORTABLE_SHELL_READY"), 10000);
                long elapsed = SystemClock.elapsedRealtime() - start;
                samples.put(new JSONObject().put("elapsed_ms", elapsed).put("exit_code", result.exitCode)
                    .put("timed_out", result.timedOut).put("stdout", result.stdout).put("stderr", result.stderr));
                evidence.put("prepared_shell_runs", samples).put("fixture_only_public_home", true)
                    .put("physical_device", false).put("pty_or_display_latency", false);
                require(!result.timedOut && result.exitCode == 0 && result.stdout.contains("LOOPY_PORTABLE_SHELL_READY"),
                    "real portable shell did not finish with its complete profile");
                require(elapsed < 8000, "prepared VM shell startup exceeded 8 seconds: " + elapsed);
            }
        }
    }

    void desktopTerminalAcceptsInputAfterStartup() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            long start = SystemClock.elapsedRealtime();
            desktop.launch("terminal");
            JSONObject window = desktop.waitWindow("loopy-terminal", null, 10000);
            require(window.optBoolean("focused"), "new terminal did not receive native window focus");
            long readyUntil = SystemClock.elapsedRealtime() + 20000;
            boolean ready = false;
            Path ipc = runner.getTargetContext().getFilesDir().toPath().resolve("wayland");
            while (SystemClock.elapsedRealtime() < readyUntil) {
                try (java.util.stream.Stream<Path> records = Files.list(ipc)) {
                    ready = records.anyMatch(path -> path.getFileName().toString().startsWith("shell-ready-" + desktop.token + "-")
                        && Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS));
                }
                if (ready) break;
                SystemClock.sleep(100);
            }
            evidence.put("actual_first_zle_ready", ready)
                .put("terminal_launch_to_first_prompt_ms", SystemClock.elapsedRealtime() - start)
                .put("shell_mode", NativeShellProfile.mode(runner.getTargetContext()));
            require(ready, "actual first shell prompt did not publish readiness");
            String witness = "/tmp/loopy-natural-terminal-" + System.nanoTime();
            evidence.put("terminal_before_input", window).put("native_before_input", NativeBridge.diagnostics());
            desktop.text("printf natural-input > " + witness + "\n");
            long until = SystemClock.elapsedRealtime() + 10000;
            do {
                if (desktop.guest("/bin/cat", witness).stdout.equals("natural-input")) {
                    evidence.put("terminal_launch_to_synthetic_input_witness_ms", SystemClock.elapsedRealtime() - start)
                        .put("actual_portable_zsh_in_foot", true).put("synthetic_android_keys", true)
                        .put("forced_compositor_focus", false).put("physical_device", false);
                    return;
                }
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            evidence.put("terminal_after_input", new JSONArray(desktop.windows()))
                .put("native_after_input", NativeBridge.diagnostics());
            int pid = window.getInt("pid");
            evidence.put("foot_cmdline", desktop.guest("/bin/cat", "/proc/" + pid + "/cmdline").stdout);
            String children = desktop.guest("/bin/cat", "/proc/" + pid + "/task/" + pid + "/children").stdout;
            evidence.put("foot_children", children);
            for (String child : children.trim().split("\\s+")) if (child.matches("[0-9]+"))
                evidence.put("child_" + child, desktop.guest("/bin/cat", "/proc/" + child + "/cmdline").stdout);
            SurfacePixels.saveFailureImage(desktop.activity.terminalSurface(),
                runner.getTargetContext().getFilesDir().toPath().resolve("natural-terminal-failure-03.png").toFile());
            throw new AssertionError("default Zsh terminal did not accept actual Android synthetic keys after startup");
        }
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
