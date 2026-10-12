package dev.loopy.desktop;

import android.app.ActivityManager;
import android.app.Instrumentation;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Records a bounded failure snapshot before the test's cleanup changes stop state. */
final class TabletStopDiagnostics {
    static void awaitStopped(Instrumentation runner, DesktopTestSession desktop, JSONObject evidence) throws Exception {
        ActivityManager manager = runner.getTargetContext().getSystemService(ActivityManager.class);
        long deadline = SystemClock.elapsedRealtime() + 12000;
        do {
            if (manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_NONE
                && desktop.activity.desktopSessionToken().isEmpty() && "stopped".equals(NativeBridge.diagnostics())) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        JSONObject failure = snapshot(runner, desktop.activity);
        evidence.put("touch_stop_failure", failure);
        throw new AssertionError("single touch stop did not continue after asynchronous unpin; " + failure);
    }

    private static JSONObject snapshot(Instrumentation runner, MainActivity activity) throws Exception {
        JSONObject result = new JSONObject();
        result.put("lock_task_state", runner.getTargetContext().getSystemService(ActivityManager.class).getLockTaskModeState())
            .put("native", limited(NativeBridge.diagnostics()));
        CountDownLatch ready = new CountDownLatch(1);
        JSONObject[] state = {null};
        boolean posted = new Handler(Looper.getMainLooper()).post(() -> {
            JSONObject value = new JSONObject();
            try {
                value.put("focus", activity.hasWindowFocus()).put("destroyed", activity.isDestroyed())
                    .put("token", activity.desktopSessionToken()).put("active_full_surface", activity.activeFullSurface());
                for (String name : new String[]{"requested", "fullscreenRequested", "inputSuspended", "unpinRequest", "connectedToken"})
                    value.put(name, field(activity, MainActivity.class, name));
                TextView status = (TextView)field(activity, MainActivity.class, "status");
                value.put("status", status == null ? JSONObject.NULL : limited(status.getText()));
                LinuxFocus focus = (LinuxFocus)field(activity, MainActivity.class, "linuxFocus");
                value.put("linux_focus_pending", field(focus, LinuxFocus.class, "pending"))
                    .put("linux_focus_deadline", field(focus, LinuxFocus.class, "deadline"))
                    .put("elapsed_realtime", SystemClock.elapsedRealtime());
                DesktopSessionService service = (DesktopSessionService)field(activity, MainActivity.class, "session");
                if (service != null) {
                    value.put("service_running", service.running()).put("service_stopping", service.stopping())
                        .put("service_needs_restart", service.needsRestart()).put("service_host_running", service.hostRunning());
                    TerminalController controller = (TerminalController)field(service, DesktopSessionService.class, "controller");
                    value.put("controller_cleanup_pending", controller.cleanupPending()).put("controller_stopping", controller.stopping());
                }
            } catch (Throwable error) {
                try { value.put("snapshot_error", error.getClass().getSimpleName()); } catch (Exception ignored) { }
            } finally { state[0] = value; ready.countDown(); }
        });
        if (posted && ready.await(1500, TimeUnit.MILLISECONDS)) result.put("activity", state[0]);
        else result.put("activity_snapshot", posted ? "main_timeout" : "main_post_refused");
        try { result.put("own_visible_windows", windows(runner)); }
        catch (RuntimeException error) { result.put("ui_snapshot_error", error.getClass().getSimpleName()); }
        return result;
    }

    private static Object field(Object owner, Class<?> type, String name) throws Exception {
        if (owner == null) return JSONObject.NULL;
        Field field = type.getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }

    private static JSONArray windows(Instrumentation runner) throws Exception {
        JSONArray result = new JSONArray();
        List<AccessibilityWindowInfo> windows = runner.getUiAutomation().getWindows();
        String expected = runner.getTargetContext().getPackageName();
        int[] budget = {0}; int inspected = 0;
        try {
            for (AccessibilityWindowInfo window : windows) {
                if (inspected++ >= 16) break;
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) continue;
                try {
                    if (!expected.equals(String.valueOf(root.getPackageName())) || result.length() >= 8) continue;
                    JSONArray nodes = new JSONArray();
                    nodes(root, nodes, budget);
                    result.put(new JSONObject().put("type", window.getType()).put("focused", window.isFocused())
                        .put("active", window.isActive()).put("nodes", nodes));
                } finally { root.recycle(); }
            }
        } finally { for (AccessibilityWindowInfo window : windows) window.recycle(); }
        return result;
    }

    private static void nodes(AccessibilityNodeInfo node, JSONArray result, int[] budget) throws Exception {
        if (budget[0]++ >= 60) return;
        if (node.isVisibleToUser() && (node.getText() != null || node.isClickable())) {
            Rect bounds = new Rect(); node.getBoundsInScreen(bounds);
            result.put(new JSONObject().put("text", limited(node.getText())).put("id", limited(node.getViewIdResourceName()))
                .put("clickable", node.isClickable()).put("enabled", node.isEnabled()).put("bounds", bounds.toShortString()));
        }
        for (int i = 0; i < node.getChildCount() && budget[0] < 60; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) { try { nodes(child, result, budget); } finally { child.recycle(); } }
        }
    }

    private static String limited(CharSequence value) {
        String text = String.valueOf(value); return text.length() > 240 ? text.substring(0, 240) : text;
    }
}
