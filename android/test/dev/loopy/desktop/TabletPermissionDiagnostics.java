package dev.loopy.desktop;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Keeps the visible blocked-launch assertion and checks the entire notice at both scroll positions. */
final class TabletPermissionDiagnostics {
    private static final String PREFIX = "Linux 전용 화면 고정을 먼저 해제하세요.";
    private static final String MESSAGE = PREFIX + " Ctrl+Alt+Esc 또는 터치 메뉴를 사용하세요.";

    static void awaitVisibleBlocked(Instrumentation runner, DesktopTestSession desktop, JSONObject evidence, String pane) throws Exception {
        String failure = pane.equals("permissions") ? "pinned settings did not explain blocked external launch"
            : "pinned IME picker was not blocked";
        long until = SystemClock.elapsedRealtime() + 12000;
        do {
            if (visibleMessage(runner)) break;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        JSONObject initial = snapshot(runner, desktop, pane, false, null);
        evidence.put(pane + "_blocked_notice_initial", initial);
        if (!visibleMessage(runner)) throw new AssertionError(failure + "; " + initial);
        require(initial.optBoolean("message_fully_visible"), "blocked settings notice is clipped; " + initial);
        requireSamePinned(runner, desktop);
        int original = initial.getInt("scroll_y");
        try {
            snapshot(runner, desktop, pane, false, 0);
            JSONObject top = snapshot(runner, desktop, pane, false, null);
            evidence.put(pane + "_blocked_notice_top", top);
            require(top.optInt("scroll_y", -1) == 0 && top.optBoolean("message_fully_visible") && visibleMessage(runner),
                "blocked settings notice is not fully visible at the content top; " + top);
            snapshot(runner, desktop, pane, true, null);
            JSONObject bottom;
            until = SystemClock.elapsedRealtime() + 12000;
            do {
                bottom = snapshot(runner, desktop, pane, false, null);
                if (bottom.optInt("scroll_y", -1) == bottom.optInt("scroll_max", -2)) break;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            evidence.put(pane + "_blocked_notice_bottom", bottom);
            require(bottom.optInt("scroll_max") > 0 && bottom.optInt("scroll_y") > 0
                && bottom.optInt("scroll_y", -1) == bottom.optInt("scroll_max", -2),
                "owned settings panel did not reach its bottom; " + bottom);
            require(visibleMessage(runner) && bottom.optBoolean("message_fully_visible"),
                "blocked settings notice disappears after scrolling; " + bottom);
            requireSamePinned(runner, desktop);
            evidence.put(pane + "_blocked_notice_visible_at_both_scroll_positions", true);
        } catch (Exception | AssertionError failureAfterScroll) {
            evidence.put(pane + "_blocked_notice_failure", snapshot(runner, desktop, pane, false, null));
            throw failureAfterScroll;
        } finally { snapshot(runner, desktop, pane, false, original); }
    }

    private static void requireSamePinned(Instrumentation runner, DesktopTestSession desktop) {
        require(runner.getTargetContext().getSystemService(ActivityManager.class).getLockTaskModeState()
            == ActivityManager.LOCK_TASK_MODE_PINNED && desktop.activity.linuxFocusActive()
            && desktop.token.equals(desktop.activity.desktopSessionToken()) && NativeBridge.diagnostics().startsWith("running:"),
            "blocked settings replaced or released the pinned Linux session");
    }

    private static boolean visibleMessage(Instrumentation runner) {
        AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow();
        if (root == null) return false;
        try {
            if (!runner.getTargetContext().getPackageName().equals(String.valueOf(root.getPackageName()))) return false;
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(PREFIX);
            boolean found = false;
            try {
                for (AccessibilityNodeInfo node : nodes)
                    if (node.isVisibleToUser() && node.getText() != null && node.getText().toString().contains(PREFIX)) found = true;
            } finally { for (AccessibilityNodeInfo node : nodes) node.recycle(); }
            return found;
        } finally { root.recycle(); }
    }

    private static JSONObject snapshot(Instrumentation runner, DesktopTestSession desktop, String pane,
            boolean bottom, Integer restore) throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        JSONObject[] result = {null};
        boolean posted = new Handler(Looper.getMainLooper()).post(() -> {
            JSONObject value = new JSONObject();
            try {
                MainActivity activity = desktop.activity;
                value.put("lock_task_state", runner.getTargetContext().getSystemService(ActivityManager.class).getLockTaskModeState())
                    .put("linux_focus_active", activity.linuxFocusActive()).put("same_token", desktop.token.equals(activity.desktopSessionToken()))
                    .put("native", limited(NativeBridge.diagnostics())).put("activity_focus", activity.hasWindowFocus())
                    .put("status", limited(activity.terminalStatus()));
                DesktopPermissions permissions = (DesktopPermissions)field(activity, MainActivity.class, "permissions");
                AlertDialog dialog = (AlertDialog)field(permissions, DesktopPermissions.class, pane.equals("permissions") ? "dialog" : "alternatives");
                value.put("dialog_showing", dialog != null && dialog.isShowing());
                if (dialog != null && dialog.isShowing()) observe(dialog.getWindow().getDecorView(), value, bottom, restore);
            } catch (Throwable failure) {
                try { value.put("snapshot_error", failure.getClass().getSimpleName()); } catch (Exception ignored) { }
            } finally { result[0] = value; ready.countDown(); }
        });
        if (!posted || !ready.await(1500, TimeUnit.MILLISECONDS))
            return new JSONObject().put("snapshot_error", posted ? "main_timeout" : "main_post_refused");
        return result[0];
    }

    private static void observe(View decor, JSONObject value, boolean bottom, Integer restore) throws Exception {
        ArrayDeque<View> pending = new ArrayDeque<>(); pending.add(decor);
        ScrollView scroll = null; TextView message = null;
        JSONArray visible = new JSONArray(); int visited = 0;
        while (!pending.isEmpty() && visited++ < 128) {
            View view = pending.removeFirst();
            if (view instanceof TextView) {
                TextView text = (TextView)view;
                if (MESSAGE.contentEquals(text.getText())) message = text;
                Rect rect = new Rect();
                if (visible.length() < 12 && text.getGlobalVisibleRect(rect) && text.getText().length() > 0)
                    visible.put(new JSONObject().put("text", limited(text.getText())).put("bounds", rect.toShortString()));
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup)view;
                for (int i = 0; i < group.getChildCount() && pending.size() < 128; i++) pending.addLast(group.getChildAt(i));
            }
        }
        value.put("visible_text", visible).put("views_inspected", visited).put("message_found", message != null);
        // The stock AlertDialog button panel also contains a ScrollView. Only
        // the scroll sibling of this notice belongs to our generated custom layout.
        if (message != null && message.getParent() instanceof ViewGroup) {
            ViewGroup layout = (ViewGroup)message.getParent();
            for (int i = 0; i < layout.getChildCount(); i++) {
                View child = layout.getChildAt(i);
                if (child instanceof ScrollView) {
                    require(scroll == null, "multiple content scroll siblings"); scroll = (ScrollView)child;
                }
            }
        }
        value.put("content_scroll_found", scroll != null).put("content_scroll_selector", "notice_parent_direct_sibling");
        Rect outer = new Rect(); boolean decorVisible = decor.getGlobalVisibleRect(outer);
        value.put("dialog_bounds", outer.toShortString());
        if (message != null) {
            Rect actual = new Rect(); boolean shown = message.getGlobalVisibleRect(actual);
            value.put("message_bounds", actual.toShortString()).put("message_width", message.getWidth())
                .put("message_height", message.getHeight()).put("message_shown", message.isShown())
                .put("message_fully_visible", shown && message.isShown() && decorVisible && outer.contains(actual)
                    && actual.width() == message.getWidth() && actual.height() == message.getHeight());
        }
        if (scroll != null) {
            int maximum = scroll.getChildCount() == 0 ? 0 : Math.max(0, scroll.getChildAt(0).getHeight()
                - (scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom()));
            Rect viewport = new Rect(); scroll.getGlobalVisibleRect(viewport);
            value.put("scroll_y", scroll.getScrollY()).put("scroll_max", maximum).put("scroll_viewport", viewport.toShortString());
            if (bottom) scroll.fullScroll(View.FOCUS_DOWN);
            if (restore != null) scroll.scrollTo(0, restore);
        }
    }

    private static Object field(Object owner, Class<?> type, String name) throws Exception {
        if (owner == null) return null;
        Field value = type.getDeclaredField(name); value.setAccessible(true); return value.get(owner);
    }
    private static String limited(CharSequence text) {
        String value = String.valueOf(text); return value.length() > 200 ? value.substring(0, 200) : value;
    }
}
