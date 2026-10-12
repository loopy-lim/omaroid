package dev.loopy.desktop;

import android.app.Instrumentation;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** The public desktop and actual focused key route stay on Wayland. */
final class WaylandEntryTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    WaylandEntryTests(Instrumentation runner) { this.runner = runner; }

    void launcherStartsNativeWaylandDesktop() throws Exception {
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(runner.getTargetContext().getPackageName());
        JSONArray entries = new JSONArray();
        for (ResolveInfo info : runner.getTargetContext().getPackageManager().queryIntentActivities(launcher, 0)) {
            entries.put(info.activityInfo.name);
            require(MainActivity.class.getName().equals(info.activityInfo.name),
                "public desktop launcher changed to a different display protocol");
        }
        require(entries.length() == 1, "Wayland must be the single public desktop entry");
        Intent launch = runner.getTargetContext().getPackageManager().getLaunchIntentForPackage(
            runner.getTargetContext().getPackageName());
        require(launch != null && Intent.ACTION_MAIN.equals(launch.getAction())
            && launch.hasCategory(Intent.CATEGORY_LAUNCHER) && launch.getComponent() != null
            && MainActivity.class.getName().equals(launch.getComponent().getClassName()),
            "Android public package launch intent does not select the Wayland desktop");
        SharedPreferences setup = runner.getTargetContext().getSharedPreferences("desktop-permissions", 0);
        boolean hadSetup = setup.contains("setup-seen"), seenSetup = setup.getBoolean("setup-seen", false);
        require(setup.edit().putBoolean("setup-seen", false).commit(), "first-run setup fixture could not be stored");
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence, launch)) {
            desktop.launch("terminal");
            JSONObject terminal = focusedTerminal(desktop);
            require("xdg_shell".equals(terminal.optString("shell")), "terminal is not a native Wayland client");
            String display = TextFiles.readString(runner.getTargetContext().getFilesDir().toPath()
                .resolve("wayland/display-" + desktop.token), StandardCharsets.UTF_8).trim();
            require(display.startsWith("wayland-"), "inner Sway Wayland display missing");
            evidence.put("launcher_entries", entries);
            evidence.put("launcher_action", desktop.activity.getIntent().getAction());
            evidence.put("launcher_api", "PackageManager.getLaunchIntentForPackage");
            evidence.put("launcher_component", launch.getComponent().flattenToShortString());
            evidence.put("desktop_selection", "MainActivity.openDesktop; respects saved tablet choice until this action");
            evidence.put("inner_wayland_display", display);
            evidence.put("wayland_terminal", terminal);
            evidence.put("terminal_process", desktop.process(terminal));
            evidence.put("native_host", NativeBridge.diagnostics());
            evidence.put("first_run_setup_fixture", true);
        } finally {
            SharedPreferences.Editor restore = setup.edit();
            if (hadSetup) restore.putBoolean("setup-seen", seenSetup); else restore.remove("setup-seen");
            require(restore.commit(), "first-run setup fixture could not be restored");
        }
    }

    void focusedKeyboardWritesExactWaylandCommand() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            desktop.launch("terminal");
            JSONObject terminal = focusedTerminal(desktop);
            require(desktop.activity.terminalSurface().hasFocus(), "Wayland Surface does not own keyboard focus");
            // Wait for bash to acquire its PTY. A mapped foot window alone is too early.
            int pid = terminal.getInt("pid");
            RuntimeResult ready = desktop.guest("/bin/sh", "-c", "for n in 1 2 3 4 5; do "
                + "for p in /proc/[0-9]*; do read c < \"$p/comm\" 2>/dev/null || continue; "
                + "[ \"$c\" = bash ] || continue; set -- $(cat \"$p/stat\" 2>/dev/null); "
                + "[ \"${4:-0}\" = " + pid + " ] && [ \"${7:-0}\" != 0 ] && exit 0; done; sleep 1; done; exit 1");
            require(ready.exitCode == 0, "focused terminal bash PTY did not become ready");
            String file = "/tmp/loopy-wayland-keys-" + System.nanoTime();
            String expected = "aAaAaAaAaAaA_wayland-native-input_0123456789";
            String command = "printf '%s' '" + expected + "' > " + file;
            long started = SystemClock.elapsedRealtime();
            typeKeys(command + "\n");
            RuntimeResult result = null;
            long until = SystemClock.elapsedRealtime() + 10000;
            do {
                result = desktop.guest("/bin/cat", file); // Read only; the keyboard is the sole writer.
                if (result.exitCode == 0 && expected.equals(result.stdout)) break;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            require(result != null && result.exitCode == 0 && expected.equals(result.stdout),
                "focused Android keyboard did not write the exact command through Wayland");
            evidence.put("keyboard_written_text", result.stdout);
            evidence.put("keyboard_command_characters", command.length());
            evidence.put("keyboard_roundtrip_elapsed_ms", SystemClock.elapsedRealtime() - started);
            String keypadFile = file + "-keypad";
            typeKeys("printf '%s' '");
            key(KeyEvent.KEYCODE_NUM_LOCK);
            for (int code = KeyEvent.KEYCODE_NUMPAD_0; code <= KeyEvent.KEYCODE_NUMPAD_9; code++) key(code);
            for (int code : new int[]{KeyEvent.KEYCODE_NUMPAD_ADD, KeyEvent.KEYCODE_NUMPAD_SUBTRACT,
                    KeyEvent.KEYCODE_NUMPAD_MULTIPLY, KeyEvent.KEYCODE_NUMPAD_DIVIDE,
                    KeyEvent.KEYCODE_NUMPAD_DOT, KeyEvent.KEYCODE_NUMPAD_EQUALS}) key(code);
            key(KeyEvent.KEYCODE_NUM_LOCK);
            typeKeys("' > " + keypadFile);
            key(KeyEvent.KEYCODE_NUMPAD_ENTER);
            String keypadExpected = "0123456789+-*/.=";
            until = SystemClock.elapsedRealtime() + 10000;
            do {
                result = desktop.guest("/bin/cat", keypadFile);
                if (result.exitCode == 0 && keypadExpected.equals(result.stdout)) break;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            require(result.exitCode == 0 && keypadExpected.equals(result.stdout),
                "numeric keypad did not write exact digits and operators through Wayland");
            evidence.put("keypad_written_text", result.stdout);
            evidence.put("keyboard_scope", "Android virtual keyboard injection through focused View/pre-IME route; not physical latency");
            evidence.put("physical_input", false);
        }
    }

    private JSONObject focusedTerminal(DesktopTestSession desktop) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        do {
            for (JSONObject window : desktop.windows()) {
                if ("loopy-terminal".equals(window.optString("app_id")) && window.optBoolean("focused"))
                    return window;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("native Wayland terminal did not receive focus");
    }

    private void typeKeys(String text) {
        KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray());
        require(events != null, "virtual keyboard could not map command");
        for (KeyEvent original : events) {
            KeyEvent event = KeyEvent.changeTimeRepeat(original, SystemClock.uptimeMillis(), 0);
            event.setSource(InputDevice.SOURCE_KEYBOARD);
            require(runner.getUiAutomation().injectInputEvent(event, true), "Android rejected focused keyboard event");
            SystemClock.sleep(8);
        }
    }
    private void key(int code) {
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent event = new KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0);
            event.setSource(InputDevice.SOURCE_KEYBOARD);
            require(runner.getUiAutomation().injectInputEvent(event, true), "Android rejected keypad key");
            SystemClock.sleep(8);
        }
    }
}
