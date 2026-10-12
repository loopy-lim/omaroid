package dev.loopy.desktop;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import org.json.JSONObject;

/** Exercises product UI and real Surface output; does not claim physical-device acceptance. */
final class DailyUseTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    DailyUseTests(Instrumentation runner) { this.runner = runner; }

    void homeRoleCandidateIsRegistered() throws Exception {
        android.content.Intent home = new android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_HOME).addCategory(android.content.Intent.CATEGORY_DEFAULT);
        boolean registered = false;
        for (android.content.pm.ResolveInfo entry : runner.getTargetContext().getPackageManager().queryIntentActivities(home, 0)) {
            if (MainActivity.class.getName().equals(entry.activityInfo.name)
                    && runner.getTargetContext().getPackageName().equals(entry.activityInfo.packageName)) registered = true;
        }
        require(registered, "Loopy is absent from Android Home candidates");
        evidence.put("home_role_candidate_registered", true);
    }

    void gpuComposesDesktopAndSurvivesSurfaceReplacement() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            awaitGles();
            evidence.put("renderer_before", NativeBridge.diagnostics());
            desktop.sway("workspace number 9");
            desktop.sway("output * bg '#1b4269' solid_color");
            DesktopSurface view = desktop.activity.terminalSurface();
            int color = awaitColor(view, 0xff1b4269);
            evidence.put("gpu_background_argb", Integer.toHexString(color));
            String token = desktop.activity.desktopSessionToken();
            runner.runOnMainSync(() -> view.setVisibility(View.GONE));
            await(() -> !view.hostRunning(), "Surface did not detach");
            require(NativeBridge.diagnostics().startsWith("running:"), "Surface loss killed the session");
            int retriesBeforeReplacement = SurfacePixels.noDataRetries();
            runner.runOnMainSync(() -> view.setVisibility(View.VISIBLE));
            await(() -> view.hostRunning(), "replacement Surface did not attach");
            awaitGles();
            awaitColor(view, 0xff1b4269);
            evidence.put("surface_replacement_no_data_retries", SurfacePixels.noDataRetries() - retriesBeforeReplacement);
            require(token.equals(desktop.activity.desktopSessionToken()), "GPU Surface replacement restarted Linux");
            evidence.put("renderer_after", NativeBridge.diagnostics());
            evidence.put("same_session_after_surface_replacement", true);
        }
    }

    void emergencyChordReturnsControlsWithoutStoppingLinux() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            String token = desktop.activity.desktopSessionToken();
            evidence.put("emergency_capture_before", hasCapture(desktop));
            emergency();
            await(() -> !desktop.activity.activeFullSurface(), "emergency chord left desktop in fullscreen");
            long releaseStarted = SystemClock.elapsedRealtime();
            await(() -> !hasCapture(desktop), "emergency chord retained pointer capture");
            evidence.put("emergency_capture_release_ms", SystemClock.elapsedRealtime() - releaseStarted);
            SystemClock.sleep(800);
            require(!hasCapture(desktop) && !desktop.activity.activeFullSurface(), "emergency exit reacquired desktop input");
            evidence.put("emergency_no_automatic_recapture", true);
            require(NativeBridge.diagnostics().startsWith("running:"), "emergency chord stopped Linux");
            require(token.equals(desktop.activity.desktopSessionToken()), "emergency chord changed Linux session");
            clickActivityText(desktop, "데스크톱");
            await(desktop.activity::activeFullSurface, "explicit desktop entry did not restore fullscreen");
            require(token.equals(desktop.activity.desktopSessionToken()), "return to desktop restarted Linux");
            evidence.put("emergency_exit_and_resume_same_session", true);
        }
    }

    void guestExitShowsExplicitRecovery() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            String previous = desktop.activity.desktopSessionToken();
            evidence.put("guest_exit_capture_before", hasCapture(desktop));
            RuntimeResult response = desktop.guest("/usr/bin/env", "SWAYSOCK=/run/loopy/sway-" + desktop.token + ".sock",
                "/usr/bin/swaymsg", "exit");
            // Sway may close IPC before replying to exit. Verify termination and recovery,
            // rather than requiring a reply from the process we asked to terminate.
            evidence.put("guest_exit_command_code", response.exitCode);
            evidence.put("guest_exit_command_stderr", response.stderr);
            await(() -> !desktop.activity.activeFullSurface(), "guest exit left hidden controls");
            await(() -> desktop.activity.terminalStatus().contains("다시 시작"), "guest exit did not offer recovery");
            await(() -> "stopped".equals(NativeBridge.diagnostics()), "exited guest retained its host");
            long releaseStarted = SystemClock.elapsedRealtime();
            await(() -> !hasCapture(desktop), "guest exit retained mouse capture");
            evidence.put("guest_exit_capture_release_ms", SystemClock.elapsedRealtime() - releaseStarted);
            SystemClock.sleep(800);
            require(!hasCapture(desktop) && !desktop.activity.activeFullSurface()
                    && "stopped".equals(NativeBridge.diagnostics()), "exited guest automatically reacquired desktop input");
            evidence.put("guest_exit_no_automatic_recapture_or_restart", true);
            clickActivityText(desktop, "데스크톱");
            await(desktop.activity::activeFullSurface, "explicit recovery did not start desktop", 30000);
            require(!previous.equals(desktop.activity.desktopSessionToken()), "recovery reused terminated Linux session");
            evidence.put("guest_exit_explicit_recovery", true);
        }
    }

    void permissionPanelReopensFromSettingsAndKeepsSession() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            String token = desktop.activity.desktopSessionToken();
            emergency();
            clickActivityText(desktop, "메뉴");
            clickAccessibleText("설정");
            clickAccessibleText("실사용 준비 · 권한/진단");
            await(() -> accessibleText("키보드와 마우스로 Linux를 사용하기 위한 Android 설정"), "permission panel did not open from settings");
            require(accessibleText("알림"), "notification capability missing from preparation panel");
            require(accessibleText("입력 우선권"), "accessibility capability missing from preparation panel");
            await(() -> !hasCapture(desktop), "dialog retained mouse capture");
            evidence.put("permission_panel_released_capture", true);
            clickAccessibleText("대체 방법");
            await(() -> accessibleText("현재 사용할 경로"), "alternative routes did not open from permissions");
            require(token.equals(desktop.activity.desktopSessionToken()) && !hasCapture(desktop),
                "alternative panel restarted Linux or retained capture");
            clickAccessibleText("알림 · 권한 준비");
            await(() -> accessibleText("키보드와 마우스로 Linux를 사용하기 위한 Android 설정"), "alternative panel did not return to permissions");
            evidence.put("alternatives_panel_round_trip_same_session", true);
            clickAccessibleText("완료");
            await(desktop.activity::hasWindowFocus, "closing permission panel did not return focus");
            require(token.equals(desktop.activity.desktopSessionToken()), "permission panel restarted Linux");
            clickActivityText(desktop, "데스크톱");
            await(desktop.activity::activeFullSurface, "closing permissions did not resume desktop");
            evidence.put("permission_panel_reopened_without_session_restart", true);
            evidence.put("notifications_granted", runner.getTargetContext().checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED);
        }
    }

    private void emergency() {
        long now = SystemClock.uptimeMillis();
        int meta = KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON;
        runner.sendKeySync(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE, 0, meta));
        runner.sendKeySync(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE, 0));
    }
    private boolean hasCapture(DesktopTestSession desktop) {
        final boolean[] captured = {false};
        runner.runOnMainSync(() -> captured[0] = desktop.activity.terminalSurface().hasPointerCapture());
        return captured[0];
    }
    private void clickActivityText(DesktopTestSession desktop, String text) {
        runner.runOnMainSync(() -> {
            ArrayList<View> found = new ArrayList<>();
            desktop.activity.getWindow().getDecorView().findViewsWithText(found, text, View.FIND_VIEWS_WITH_TEXT);
            for (View view : found) if (view.isShown() && view.isClickable()) { view.performClick(); return; }
            throw new AssertionError("visible Android control absent: " + text);
        });
    }
    private boolean accessibleText(String text) {
        AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow();
        if (root == null) return false;
        try { return !root.findAccessibilityNodeInfosByText(text).isEmpty(); }
        finally { root.recycle(); }
    }
    private void clickAccessibleText(String text) {
        await(() -> {
            AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow();
            if (root == null) return false;
            try {
                for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(text)) {
                    AccessibilityNodeInfo target = node;
                    for (int i = 0; target != null && i < 5; i++, target = target.getParent()) {
                        if (target.isClickable() && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                    }
                }
                return false;
            } finally { root.recycle(); }
        }, "clickable dialog control absent: " + text);
    }
    private static void awaitGles() {
        await(() -> NativeBridge.diagnostics().contains("renderer=gles"), "GPU renderer unavailable: " + NativeBridge.diagnostics());
        require(NativeBridge.diagnostics().contains("glRenderer="), "GL renderer identity missing");
    }
    private static int awaitColor(DesktopSurface view, int expected) throws Exception {
        long until = SystemClock.elapsedRealtime() + 6000;
        int actual;
        do {
            actual = SurfacePixels.pixel(view, view.getWidth() * 3 / 4, view.getHeight() * 3 / 4);
            if (actual == expected) return actual;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("GPU displayed wrong color: " + Integer.toHexString(actual));
    }
    private static void await(java.util.function.BooleanSupplier condition, String message) {
        await(condition, message, 8000);
    }
    private static void await(java.util.function.BooleanSupplier condition, String message, long timeout) {
        long until = SystemClock.elapsedRealtime() + timeout;
        do { if (condition.getAsBoolean()) return; SystemClock.sleep(50); }
        while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError(message);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
