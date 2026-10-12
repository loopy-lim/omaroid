package dev.loopy.desktop;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import java.io.File;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Opens a bundled document through the real GTK chooser using Android key events. */
final class EditorWorkflow {
    private EditorWorkflow() { }

    static void openWelcome(DesktopTests test, Instrumentation runner, DesktopSurface surface,
                            JSONObject editor) throws Exception {
        int pid = editor.getInt("pid");
        JSONObject rect = editor.getJSONObject("rect");
        long editorPixels = pixels(surface, rect);
        long beforeFrames = NativeBridge.frameCount();
        test.ctrlKey(KeyEvent.KEYCODE_O);
        long until = SystemClock.elapsedRealtime() + 12000;
        JSONObject dialog = null;
        long dialogPixels = editorPixels;
        do {
            dialog = null;
            for (JSONObject node : test.windows(test.queryObject("get_tree"))) {
                if (node.optInt("pid") == pid && node.optString("name").contains("Open File")) dialog = node;
            }
            if (dialog != null && dialog.optBoolean("visible") && dialog.optBoolean("focused")
                && NativeBridge.frameCount() > beforeFrames) {
                dialogPixels = pixels(surface, rect);
                if (dialogPixels != editorPixels) break;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        if (dialog == null || !dialog.optBoolean("visible") || !dialog.optBoolean("focused")
            || dialogPixels == editorPixels) fail(test, runner, surface, rect, pid, "Open File dialog did not focus and render");

        JSONObject chooserRect = dialog.getJSONObject("rect");
        long beforeLocationPixels = pixels(surface, chooserRect);
        long beforeLocationFrames = NativeBridge.frameCount();
        long locationStart = SystemClock.elapsedRealtime();
        test.ctrlKey(KeyEvent.KEYCODE_L);
        until = locationStart + 12000;
        boolean locationReady = false;
        do {
            locationReady = focusedChooser(test, pid) && NativeBridge.frameCount() > beforeLocationFrames
                && pixels(surface, chooserRect) != beforeLocationPixels;
            if (locationReady) break;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        if (!locationReady) fail(test, runner, surface, rect, pid, "Open File location entry did not render");
        test.evidence.put("editor_location_ready", true);
        test.evidence.put("editor_location_ready_elapsed_ms", SystemClock.elapsedRealtime() - locationStart);
        test.evidence.put("editor_location_ready_frame_delta", NativeBridge.frameCount() - beforeLocationFrames);
        sendSlowText(runner, "/root/Welcome.md");
        enter(runner);
        int enters = 1;
        boolean opened = waitOpened(test, surface, rect, pid, dialogPixels, 4000);
        if (!opened) {
            if (!focusedChooser(test, pid))
                fail(test, runner, surface, rect, pid, "Open File dialog lost focus before second Enter");
            enter(runner);
            enters = 2;
            opened = waitOpened(test, surface, rect, pid, dialogPixels, 12000);
        }
        if (!opened) fail(test, runner, surface, rect, pid, "Mousepad did not render /root/Welcome.md after Open File dialog");
        test.evidence.put("editor_open_file_dialog_mapped", true);
        test.evidence.put("editor_welcome_file_rendered", true);
        test.evidence.put("editor_open_enter_count", enters);
    }

    private static void enter(Instrumentation runner) {
        runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
    }

    private static void sendSlowText(Instrumentation runner, String text) {
        KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray());
        if (events == null) throw new AssertionError("Android could not map editor test path");
        for (KeyEvent event : events) { runner.sendKeySync(event); SystemClock.sleep(20); }
    }

    private static boolean focusedChooser(DesktopTests test, int pid) throws Exception {
        for (JSONObject node : test.windows(test.queryObject("get_tree"))) {
            if (node.optInt("pid") == pid && node.optString("name").contains("Open File")
                && node.optBoolean("visible") && node.optBoolean("focused")) return true;
        }
        return false;
    }

    private static boolean waitOpened(DesktopTests test, DesktopSurface surface, JSONObject rect,
                                      int pid, long dialogPixels, long timeout) throws Exception {
        long until = SystemClock.elapsedRealtime() + timeout;
        do {
            boolean chooserOpen = false;
            boolean titledEditor = false;
            for (JSONObject node : test.windows(test.queryObject("get_tree"))) {
                if (node.optInt("pid") != pid) continue;
                chooserOpen |= node.optString("name").contains("Open File");
                titledEditor |= node.optString("app_id").contains("mousepad")
                    && node.optString("name").contains("Welcome.md") && node.optBoolean("visible");
            }
            if (!chooserOpen && titledEditor && pixels(surface, rect) != dialogPixels) return true;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        return false;
    }

    private static long pixels(DesktopSurface surface, JSONObject rect) throws Exception {
        return SurfacePixels.regionHash(surface, rect.getInt("x"), rect.getInt("y"),
            rect.getInt("width"), rect.getInt("height"));
    }

    private static void fail(DesktopTests test, Instrumentation runner, DesktopSurface surface, JSONObject rect,
                             int pid, String message) throws Exception {
        JSONArray windows = new JSONArray();
        List<JSONObject> nodes = test.windows(test.queryObject("get_tree"));
        for (JSONObject node : nodes) {
            if (node.optInt("pid") != pid) continue;
            JSONObject metadata = new JSONObject();
            metadata.put("name", node.optString("name"));
            metadata.put("focused", node.optBoolean("focused"));
            metadata.put("visible", node.optBoolean("visible"));
            metadata.put("pid", node.optInt("pid"));
            metadata.put("rect", node.optJSONObject("rect"));
            windows.put(metadata);
        }
        JSONObject details = new JSONObject();
        details.put("windows", windows);
        details.put("editor_rect_hash", pixels(surface, rect));
        details.put("surface_frames", NativeBridge.frameCount());
        File image = new File(runner.getTargetContext().getFilesDir(), "editor-open-failure.png");
        try {
            SurfacePixels.saveFailureImage(surface, image);
            details.put("failure_image", image.getName());
        } catch (Exception | AssertionError captureError) {
            details.put("failure_image_error", captureError.getClass().getSimpleName());
        }
        test.evidence.put("editor_open_failure", details);
        throw new AssertionError(message + "; " + details);
    }
}
