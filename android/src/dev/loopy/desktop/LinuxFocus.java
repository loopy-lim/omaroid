package dev.loopy.desktop;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.os.SystemClock;
import java.util.function.Consumer;

/** Requests Android screen pinning; platform state, not a preference, owns the result. */
final class LinuxFocus {
    private final Activity activity;
    private final Consumer<String> error;
    private boolean pending;
    private long deadline;

    LinuxFocus(Activity activity, Consumer<String> error) {
        this.activity = activity; this.error = error;
    }
    void request() {
        pending = true; deadline = SystemClock.elapsedRealtime() + 30000;
    }
    void poll(boolean ready) {
        if (!pending) return;
        if (SystemClock.elapsedRealtime() >= deadline) {
            pending = false; error.accept("Linux 화면이 준비되지 않아 화면 고정을 취소했습니다."); return;
        }
        if (!ready || !activity.hasWindowFocus()) return;
        KeyguardManager guard = activity.getSystemService(KeyguardManager.class);
        if (guard == null || guard.isKeyguardLocked()) return;
        pending = false;
        try { activity.startLockTask(); }
        catch (RuntimeException unavailable) { error.accept("화면 고정을 시작하지 못했습니다. Android 설정에서 화면 고정을 확인하세요."); }
    }
    boolean active() {
        ActivityManager manager = activity.getSystemService(ActivityManager.class);
        return manager != null && manager.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE;
    }
    boolean release() {
        pending = false;
        if (!active()) return true;
        try {
            activity.stopLockTask();
            return !active();
        } catch (RuntimeException unavailable) {
            error.accept("화면 고정을 해제하지 못했습니다. Android의 화면 고정 해제 동작을 사용하세요.");
            return false;
        }
    }
    String status() {
        ActivityManager manager = activity.getSystemService(ActivityManager.class);
        int state = manager == null ? ActivityManager.LOCK_TASK_MODE_NONE : manager.getLockTaskModeState();
        if (state == ActivityManager.LOCK_TASK_MODE_LOCKED) return "Linux 전용 · 관리 기기 잠금";
        if (state == ActivityManager.LOCK_TASK_MODE_PINNED) return "Linux 전용 · 화면 고정 중";
        return "화면 고정 꺼짐";
    }
}
