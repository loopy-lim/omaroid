package dev.loopy.desktop;

import android.app.ActivityManager;
import android.app.Instrumentation;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Test-only physical approval of the current, known Android SystemUI pin request. */
final class SystemPinApproval {
    private static final String PACKAGE = "com.android.systemui";
    private static final String BUTTON = PACKAGE + ":id/screen_pinning_ok_button";
    private static final long DEADLINE_MS = 12000;

    static void approve(Instrumentation runner, int taskId, JSONObject evidence) throws JSONException {
        ActivityManager manager = runner.getTargetContext().getSystemService(ActivityManager.class);
        long start = SystemClock.elapsedRealtime(), deadline = start + DEADLINE_MS;
        Trace trace = new Trace(start, taskId, evidence);
        Prompt stable = null;
        long stableSince = start, lastTouch = start - 300;
        int attempts = 0, firstWindow = -1;
        boolean gone = false, replaced = false;
        try {
            while (SystemClock.elapsedRealtime() < deadline) {
                long now = SystemClock.elapsedRealtime();
                int mode = manager.getLockTaskModeState();
                Prompt prompt = currentPrompt(runner);
                if (mode == ActivityManager.LOCK_TASK_MODE_PINNED) {
                    trace.sample(prompt, mode, null, 0, true); return;
                }
                if (prompt == null) { if (firstWindow != -1) gone = true; stable = null; }
                else {
                    if (firstWindow == -1) firstWindow = prompt.windowId;
                    if (firstWindow != prompt.windowId) replaced = true;
                    if (!prompt.ready()) stable = null;
                    else if (!prompt.same(stable)) { stable = prompt; stableSince = now; }
                }
                long stableMs = stable == null ? 0 : now - stableSince;
                trace.sample(prompt, mode, null, stableMs, false);
                if (!gone && !replaced && mode == ActivityManager.LOCK_TASK_MODE_NONE && attempts < 3
                        && stable != null && stableMs >= 200 && now - lastTouch >= 300) {
                    // Re-fetch and refresh the known button immediately before using its coordinates.
                    Prompt fresh = currentPrompt(runner);
                    mode = manager.getLockTaskModeState();
                    if (mode == ActivityManager.LOCK_TASK_MODE_PINNED) {
                        trace.sample(fresh, mode, null, stableMs, true); return;
                    }
                    if (fresh == null) { gone = true; stable = null; }
                    else if (fresh.windowId != firstWindow) { replaced = true; stable = null; }
                    else if (!fresh.ready() || !fresh.same(stable)) {
                        stable = fresh.ready() ? fresh : null; stableSince = SystemClock.elapsedRealtime();
                    } else if (mode == ActivityManager.LOCK_TASK_MODE_NONE && SystemClock.elapsedRealtime() < deadline) {
                        lastTouch = SystemClock.elapsedRealtime(); attempts++;
                        boolean accepted = touch(runner, fresh);
                        trace.sample(fresh, manager.getLockTaskModeState(), accepted, stableMs, true);
                    }
                }
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining > 0) SystemClock.sleep(Math.min(50, remaining));
            }
            int mode = manager.getLockTaskModeState();
            trace.sample(currentPrompt(runner), mode, null, 0, true);
            if (mode != ActivityManager.LOCK_TASK_MODE_PINNED)
                throw new AssertionError("system did not approve pinning within 12s");
        } catch (RuntimeException failure) {
            throw new AssertionError("screen-pinning approval observation failed", failure);
        } finally {
            trace.record.put("tap_attempts", attempts).put("prompt_disappeared", gone).put("window_replaced", replaced)
                .put("elapsed_ms", SystemClock.elapsedRealtime() - start).put("deadline_ms", DEADLINE_MS)
                .put("actual_pin", manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_PINNED);
        }
    }

    private static final class Prompt {
        final int windowId;
        final Rect bounds;
        final boolean visible, enabled, clickable;
        Prompt(int id, AccessibilityNodeInfo node) {
            windowId = id; bounds = new Rect(); node.getBoundsInScreen(bounds);
            visible = node.isVisibleToUser(); enabled = node.isEnabled(); clickable = node.isClickable();
        }
        boolean ready() { return visible && enabled && clickable && !bounds.isEmpty(); }
        boolean same(Prompt other) { return other != null && windowId == other.windowId && bounds.equals(other.bounds); }
    }

    private static Prompt currentPrompt(Instrumentation runner) {
        List<AccessibilityWindowInfo> windows = runner.getUiAutomation().getWindows();
        try {
            for (int i = 0; i < windows.size() && i < 16; i++) {
                AccessibilityWindowInfo window = windows.get(i);
                if (window.getId() < 0) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) continue;
                try {
                    if (!PACKAGE.equals(String.valueOf(root.getPackageName()))) continue;
                    Prompt result = find(root, window.getId(), new int[]{0});
                    if (result != null) return result;
                } finally { root.recycle(); }
            }
            return null;
        } finally { for (AccessibilityWindowInfo window : windows) window.recycle(); }
    }

    private static Prompt find(AccessibilityNodeInfo node, int windowId, int[] visited) {
        if (++visited[0] > 120) return null;
        if (PACKAGE.equals(String.valueOf(node.getPackageName())) && BUTTON.equals(node.getViewIdResourceName())) {
            if (!node.refresh()) return null;
            if (PACKAGE.equals(String.valueOf(node.getPackageName())) && BUTTON.equals(node.getViewIdResourceName()))
                return new Prompt(windowId, node);
        }
        for (int i = 0; i < node.getChildCount() && visited[0] < 120; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) { visited[0]++; continue; }
            try { Prompt result = find(child, windowId, visited); if (result != null) return result; }
            finally { child.recycle(); }
        }
        return null;
    }

    private static boolean touch(Instrumentation runner, Prompt prompt) {
        long down = SystemClock.uptimeMillis();
        boolean accepted = true;
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                prompt.bounds.centerX(), prompt.bounds.centerY(), 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try { accepted &= runner.getUiAutomation().injectInputEvent(event, true); }
            finally { event.recycle(); }
        }
        return accepted;
    }

    private static final class Trace {
        final long start;
        final int taskId;
        final JSONArray samples = new JSONArray();
        final JSONObject record;
        long lastSample = -1000;
        String previous = "";
        Trace(long start, int taskId, JSONObject evidence) throws JSONException {
            this.start = start; this.taskId = taskId;
            record = new JSONObject().put("samples", samples); evidence.put("system_pin_approval", record);
        }
        void sample(Prompt prompt, int mode, Boolean accepted, long stableMs, boolean force) throws JSONException {
            long elapsed = SystemClock.elapsedRealtime() - start;
            String state = prompt == null ? "absent" : prompt.windowId + ":" + prompt.bounds.left + ":" + prompt.bounds.top
                + ":" + prompt.bounds.right + ":" + prompt.bounds.bottom + ":" + prompt.visible + ":" + prompt.enabled
                + ":" + prompt.clickable + ":" + (stableMs >= 200);
            state += ":" + mode;
            if (!force && state.equals(previous) && elapsed - lastSample < 1000) return;
            previous = state; lastSample = elapsed;
            if (samples.length() == 24) samples.remove(0);
            JSONArray bounds = new JSONArray();
            if (prompt != null) bounds.put(prompt.bounds.left).put(prompt.bounds.top).put(prompt.bounds.right).put(prompt.bounds.bottom);
            samples.put(new JSONObject().put("elapsed_ms", elapsed).put("task_id", taskId)
                .put("window_id", prompt == null ? -1 : prompt.windowId).put("bounds", bounds)
                .put("visible", prompt != null && prompt.visible).put("enabled", prompt != null && prompt.enabled)
                .put("clickable", prompt != null && prompt.clickable).put("ready", prompt != null && prompt.ready())
                .put("bounds_stable_ms", stableMs).put("touch_accepted", accepted == null ? JSONObject.NULL : accepted)
                .put("lock_task_mode", mode).put("actual_pin", mode == ActivityManager.LOCK_TASK_MODE_PINNED));
        }
    }
}
