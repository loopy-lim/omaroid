package dev.loopy.desktop;

import android.content.Context;
import android.view.InputDevice;
import android.view.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Synthetic Android hardware keys → real routers/jobs → original compositor state. */
final class OmarchySemanticFixture {
    static JSONObject verify(Context context, Path ipc, String token, OmarchyControlFixture control) throws Exception {
        JSONObject owner = owner(context, ipc, token, control);
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        JSONArray switches = new JSONArray(), moves = new JSONArray();
        try (DesktopCommands commands = new DesktopCommands(context, failures::add)) {
            commands.session(token, true);
            KeyboardRouter router = new KeyboardRouter(new InputSettings(InputSettings.Modifier.CTRL_ALT, false, 1, 1, true),
                new KeyboardRouter.Output() {
                    public void key(int code, boolean down) { NativeBridge.key(code, down); }
                    public void shortcut(KeyboardRouter.Shortcut action) {
                        String name = action.name();
                        if (name.startsWith("WORKSPACE_SELECT_")) commands.workspace(name.substring("WORKSPACE_SELECT_".length()));
                        else if (name.startsWith("WORKSPACE_MOVE_")) commands.moveWorkspace(name.substring("WORKSPACE_MOVE_".length()));
                        else throw new AssertionError("unexpected semantic numeric shortcut " + action);
                    }
                });
            try {
                for (int number = 1; number <= 10; number++) {
                    long started = android.os.SystemClock.elapsedRealtime();
                    chord(router, number, false); waitWorkspace(control, number);
                    switches.put(new JSONObject().put("destination", number).put("active_workspace", control.workspace())
                        .put("observed_ms", android.os.SystemClock.elapsedRealtime() - started));
                }
                for (int number = 2; number <= 10; number++) {
                    int previous = control.windowWorkspace();
                    chord(router, previous, false); waitWorkspace(control, previous);
                    chord(router, number, true); waitWindow(control, number);
                    if (control.workspace() != previous) throw new AssertionError("semantic Meta+Shift move followed its window");
                    moves.put(new JSONObject().put("destination", number).put("active_workspace", previous));
                }
                chord(router, 10, false); waitWorkspace(control, 10);
                chord(router, 1, true); waitWindow(control, 1);
                if (control.workspace() != 10) throw new AssertionError("semantic Meta+Shift+1 followed its window");
                moves.put(new JSONObject().put("destination", 1).put("active_workspace", 10));
                chord(router, 1, false); waitWorkspace(control, 1);
                if (!failures.isEmpty() || Files.exists(ipc.resolve("error-" + token + ".log")))
                    throw new AssertionError("production action queue failed: " + failures);
                return new JSONObject().put("worker_owner", owner).put("android_key_router", true)
                    .put("production_desktop_commands", true).put("original_config_autostart", true)
                    .put("meta_switches", switches).put("meta_shift_moves", moves).put("physical_device", false)
                    .put("latency_note", "observed_ms includes a separate hyprctl observation; not key-to-photon or physical typing");
            } finally { router.release(); commands.session(null); }
        }
    }
    static JSONObject owner(Context context, Path ipc, String token, OmarchyControlFixture control) throws Exception {
        Path ready = ipc.resolve("actions-" + token + ".ready.json");
        long until = android.os.SystemClock.elapsedRealtime() + 30000;
        while (!Files.isRegularFile(ready) && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(20);
        if (!Files.isRegularFile(ready)) throw new AssertionError("production semantic worker must start from original config");
        JSONObject owner = new JSONObject(Files.readString(ready));
        if (owner.getInt("uid") != android.os.Process.myUid() || !token.equals(owner.getString("token"))
                || !control.signature().equals(owner.getString("signature")))
            throw new AssertionError("actual compositor instance owns the production action worker");
        return owner;
    }

    private static void key(KeyboardRouter router, int code, int scan, boolean down) {
        long now = android.os.SystemClock.uptimeMillis();
        KeyEvent event = new KeyEvent(now, now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP,
            code, 0, 0, 0, scan, 0, InputDevice.SOURCE_KEYBOARD);
        if (!router.key(event)) throw new AssertionError("actual Android synthetic hardware event not consumed");
    }
    private static void chord(KeyboardRouter router, int number, boolean shift) {
        key(router, KeyEvent.KEYCODE_META_LEFT, 125, true);
        if (shift) key(router, KeyEvent.KEYCODE_SHIFT_LEFT, 42, true);
        int code = KeyEvent.KEYCODE_0 + number % 10, scan = number == 10 ? 11 : number + 1;
        key(router, code, scan, true); key(router, code, scan, false);
        if (shift) key(router, KeyEvent.KEYCODE_SHIFT_LEFT, 42, false);
        key(router, KeyEvent.KEYCODE_META_LEFT, 125, false);
    }
    private static void waitWorkspace(OmarchyControlFixture control, int expected) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 5000;
        while (control.workspace() != expected && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(20);
        if (control.workspace() != expected) throw new AssertionError("semantic workspace " + expected);
    }
    private static void waitWindow(OmarchyControlFixture control, int expected) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 5000;
        while (control.windowWorkspace() != expected && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(20);
        if (control.windowWorkspace() != expected) throw new AssertionError("semantic silent window move " + expected);
    }
    private OmarchySemanticFixture() { }
}
