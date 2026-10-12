package dev.loopy.desktop;

import android.app.Instrumentation;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.lang.reflect.Field;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Actual Activity observer refresh and polling; synthetic keys do not prove physical HID behavior. */
final class AutoDockTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    AutoDockTests(Instrumentation runner) { this.runner = runner; }

    void emergencyExitSurvivesAutomaticDeviceRefresh() throws Exception {
        SharedPreferences preferences = runner.getTargetContext().getSharedPreferences("desktop-preferences", 0);
        boolean hadMode = preferences.contains("mode");
        String previousMode = preferences.getString("mode", "DESKTOP");
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            Field field = MainActivity.class.getDeclaredField("devices");
            field.setAccessible(true);
            InputDevices observer = (InputDevices) field.get(desktop.activity);
            InputDevices.Snapshot snapshot = observer.current();
            evidence.put("observed_keyboard_count", snapshot.keyboardCount);
            evidence.put("observed_pointer_count", snapshot.pointerCount);
            evidence.put("physical_input", false);
            require(snapshot.hasKeyboard || snapshot.hasPointer, "AUTO case requires a VM-reported hardware input capability");
            String token = desktop.activity.desktopSessionToken();
            runner.runOnMainSync(() -> desktop.activity.chooseMode(ModePolicy.Choice.AUTO));
            await(desktop.activity::activeFullSurface, "AUTO selection did not enter desktop");
            evidence.put("automatic_capture_before_exit", hasCapture(desktop));
            long now = SystemClock.uptimeMillis();
            int meta = KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON;
            runner.sendKeySync(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE, 0, meta));
            runner.sendKeySync(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE, 0));
            await(() -> !desktop.activity.activeFullSurface() && !hasCapture(desktop), "AUTO emergency exit retained fullscreen/capture");
            JSONArray checkpoints = new JSONArray();
            evidence.put("automatic_refresh_checkpoints", checkpoints);
            for (int i = 0; i < 3; i++) {
                runner.runOnMainSync(observer::refresh);
                SystemClock.sleep(300); // Let the real 250 ms Activity poll observe each refresh.
                boolean[] state = state(desktop);
                boolean fullscreen = state[0], captured = state[1];
                checkpoints.put(new JSONObject().put("refresh", i + 1).put("fullscreen", fullscreen).put("capture", captured));
                require(!fullscreen && !captured, "AUTO descriptor refresh reversed emergency input release");
            }
            require(token.equals(desktop.activity.desktopSessionToken()) && NativeBridge.diagnostics().startsWith("running:"),
                "AUTO emergency refresh stopped or restarted Linux");
            evidence.put("automatic_emergency_preserves_controls", true);
            runner.runOnMainSync(desktop.activity::openDesktop);
            await(desktop.activity::activeFullSurface, "explicit desktop entry did not restore AUTO fullscreen");
            require(token.equals(desktop.activity.desktopSessionToken()), "explicit AUTO desktop return restarted Linux");
            evidence.put("automatic_explicit_return_same_session", true);
        } finally {
            SharedPreferences.Editor restore = preferences.edit();
            if (hadMode) restore.putString("mode", previousMode); else restore.remove("mode");
            require(restore.commit(), "AUTO test could not restore previous mode preference");
        }
    }
    private boolean hasCapture(DesktopTestSession desktop) {
        return state(desktop)[1];
    }
    private boolean[] state(DesktopTestSession desktop) {
        final boolean[] value = {false, false};
        runner.runOnMainSync(() -> {
            value[0] = desktop.activity.activeFullSurface();
            value[1] = desktop.activity.terminalSurface().hasPointerCapture();
        });
        return value;
    }
    private static void await(BooleanSupplier condition, String message) {
        long until = SystemClock.elapsedRealtime() + 8000;
        while (SystemClock.elapsedRealtime() < until) {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(40);
        }
        throw new AssertionError(message);
    }
}
