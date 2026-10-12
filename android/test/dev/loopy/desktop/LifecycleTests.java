package dev.loopy.desktop;

import android.app.Instrumentation;
import android.graphics.SurfaceTexture;
import android.os.SystemClock;
import android.view.Surface;
import android.view.View;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real session and abandoned-producer recovery, without test hooks in production. */
final class LifecycleTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    LifecycleTests(Instrumentation runner) { this.runner = runner; }

    void failedOmarchyPreparationKeepsCurrentDesktop() throws Exception {
        OmarchyRuntimeCatalog catalog;
        try (java.io.InputStream source = runner.getTargetContext().getAssets().open("omarchy-runtime.properties")) {
            catalog = OmarchyRuntimeCatalog.read(source);
        }
        require(ArchRootfsInstaller.installedVersion(runner.getTargetContext().getFilesDir().toPath(), catalog.spec) == null,
            "missing-image recovery fixture requires an app without the new Omarchy image");
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            String original = desktop.activity.desktopSessionToken();
            // Isolate lifecycle/input ownership from first-run portable zsh compilation.
            // Sway starts the real installed foot and focuses the new window normally.
            desktop.sway("exec foot --app-id=loopy-preparation-input /bin/sh");
            await(() -> {
                try { return desktop.windows().stream().anyMatch(window -> window.optBoolean("focused")
                    && window.optString("app_id").equals("loopy-preparation-input")); }
                catch (Exception ignored) { return false; }
            }, "baseline terminal launch did not gain native compositor focus", 10000);
            String baseline = "/tmp/loopy-preflight-baseline-" + System.nanoTime();
            desktop.text("printf baseline-ok > " + baseline + "\n");
            await(() -> {
                try { return desktop.guest("/bin/cat", baseline).stdout.equals("baseline-ok"); }
                catch (Exception ignored) { return false; }
            }, "baseline synthetic keyboard did not reach the terminal before transition", 20000);
            evidence.put("synthetic_input_baseline_passed", true).put("before_transition", snapshot(desktop.activity, 0));
            runner.runOnMainSync(() -> desktop.activity.chooseDesktop(DisplayProfile.OMARCHY));
            await(() -> desktop.activity.terminalStatus().contains("현재 세션을 유지했습니다"),
                "missing Omarchy image did not report preserved current session", 10000);
            DesktopSessionService service = DesktopSessionService.current();
            require(service != null && service.running() && service.profile() == DisplayProfile.DESKTOP,
                "failed preparation replaced the running Sway session");
            require(original.equals(desktop.activity.desktopSessionToken()), "preflight failure changed the desktop identity");
            require(DesktopPreferences.profile(runner.getTargetContext()) == DisplayProfile.DESKTOP,
                "failed transition persisted an unusable desktop choice");
            evidence.put("after_transition", snapshot(desktop.activity, 0)).put("same_guest_token", original.equals(desktop.activity.desktopSessionToken()));
            String witness = "/tmp/loopy-preflight-kept-" + System.nanoTime();
            desktop.text("printf input-kept > " + witness + "\n");
            await(() -> {
                try { return desktop.guest("/bin/cat", witness).stdout.equals("input-kept"); }
                catch (Exception ignored) { return false; }
            }, "synthetic keyboard did not reach the existing terminal after preparation failed", 10000);
            SurfacePixels.awaitDesktopInk(desktop.activity.terminalSurface());
            evidence.put("same_guest_after_omarchy_preflight_failure", true)
                .put("synthetic_keyboard_still_reaches_existing_terminal", true)
                .put("desktop_choice_preserved", true);
        }
    }

    void queuedRecoveryRestoresFullscreen() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            String previous = desktop.activity.desktopSessionToken();
            runner.runOnMainSync(() -> {
                DesktopSessionService service = DesktopSessionService.current();
                require(service != null && service.running(), "owned guest is absent");
                service.stopSession();
                desktop.activity.openDesktop();
                require(service.stopping(), "recovery was not queued during guest cleanup");
                require(!desktop.activity.activeFullSurface(), "old ready marker hid controls during cleanup");
            });
            await(desktop.activity::activeFullSurface, "queued recovery lost explicit fullscreen intent", 30000);
            String current = desktop.activity.desktopSessionToken();
            require(!previous.equals(current), "queued recovery reused the terminated guest");
            require(new java.io.File(runner.getTargetContext().getFilesDir(), "wayland/ready-" + current).isFile(),
                "recovery entered fullscreen before the new guest was ready");
            SurfacePixels.awaitDesktopInk(desktop.activity.terminalSurface());
            evidence.put("queued_recovery_new_token", true);
            evidence.put("queued_recovery_fullscreen", true);
        }
    }

    void displayFailureReturnsControlsAndPreservesLinux() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            String token = desktop.activity.desktopSessionToken();
            DesktopSurface view = desktop.activity.terminalSurface();
            evidence.put("presentation_failure_baseline", snapshot(desktop.activity, 0));
            AtomicLong producer = new AtomicLong();
            runner.runOnMainSync(() -> {
                SurfaceTexture consumer = new SurfaceTexture(false);
                consumer.setDefaultBufferSize(view.getWidth(), view.getHeight());
                Surface surface = new Surface(consumer);
                try {
                    producer.set(NativeBridge.attachSurface(surface));
                    require(producer.get() != 0, "test-owned producer did not attach");
                } finally {
                    // The native window retains its reference; abandon its actual consumer.
                    consumer.release(); surface.release();
                }
            });
            evidence.put("test_owned_surface_token", producer.get());
            awaitPresentationFailure(desktop.activity, 8000);
            require(visibleControl(desktop.activity, "데스크톱"), "presentation failure left Android controls hidden");
            require(!desktop.activity.activeFullSurface(), "presentation failure kept fullscreen ownership");
            require(!view.hasPointerCapture(), "presentation failure retained mouse capture");
            SystemClock.sleep(800); // More than three UI poll ticks; automatic retry must remain blocked.
            require(NativeBridge.surfaceToken() == 0, "failed output automatically reattached");
            require(NativeBridge.diagnostics().startsWith("running:"), "presentation failure killed the Linux host");
            require(token.equals(desktop.activity.desktopSessionToken()), "presentation failure restarted Linux");
            evidence.put("failed_output_diagnostics", NativeBridge.diagnostics());
            evidence.put("presentation_failure_controls_visible", true);
            evidence.put("presentation_failure_no_automatic_retry", true);
            clickControl(desktop.activity, "데스크톱");
            await(desktop.activity::activeFullSurface, "explicit output retry did not restore fullscreen", 10000);
            await(() -> NativeBridge.diagnostics().contains("renderer=gles"), "explicit retry did not restore GLES", 8000);
            require(token.equals(desktop.activity.desktopSessionToken()), "output retry replaced the Linux guest");
            evidence.put("same_guest_after_explicit_output_retry", true);
            evidence.put("output_retry_state", snapshot(desktop.activity, 0));
            // The harness dismissed the startup menu. Verify new guest pixels on
            // the recovered Surface instead of expecting that closed menu again.
            desktop.sway("output * bg '#2468ac' solid_color");
            awaitRestoredBackground(view, 0xff2468ac);
        }
    }

    private void awaitRestoredBackground(DesktopSurface view, int expected) throws Exception {
        long started = SystemClock.elapsedRealtime();
        int x = view.getWidth() * 3 / 4, y = view.getHeight() * 3 / 4;
        int color;
        do {
            color = SurfacePixels.pixel(view, x, y);
            evidence.put("restored_surface_pixel_probe", new JSONObject().put("x", x).put("y", y)
                .put("expected_argb", String.format("%08x", expected)).put("observed_argb", String.format("%08x", color))
                .put("elapsed_ms", SystemClock.elapsedRealtime() - started));
            if (color == expected) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() - started < 6000);
        throw new AssertionError("recovered Surface did not show commanded background: " + Integer.toHexString(color));
    }

    private void awaitPresentationFailure(MainActivity activity, long timeout) throws Exception {
        JSONArray observations = new JSONArray();
        evidence.put("presentation_failure_observations", observations);
        long started = SystemClock.elapsedRealtime();
        do {
            JSONObject state = snapshot(activity, SystemClock.elapsedRealtime() - started);
            observations.put(state); // Preserve the failing wait as evidence before assertions.
            if (state.getString("status").contains("화면 표시 오류")) return;
            SystemClock.sleep(250);
        } while (SystemClock.elapsedRealtime() - started < timeout);
        observations.put(snapshot(activity, SystemClock.elapsedRealtime() - started));
        throw new AssertionError("presentation failure did not expose recovery");
    }
    private JSONObject snapshot(MainActivity activity, long elapsed) {
        AtomicReference<JSONObject> result = new AtomicReference<>();
        runner.runOnMainSync(() -> {
            try {
                DesktopSessionService service = DesktopSessionService.current();
                result.set(new JSONObject().put("elapsed_ms", elapsed).put("status", activity.terminalStatus())
                    .put("diagnostics", NativeBridge.diagnostics()).put("native_surface_token", NativeBridge.surfaceToken())
                    .put("view_host_running", activity.terminalSurface().hostRunning())
                    .put("active_full_surface", activity.activeFullSurface()).put("guest_token", activity.desktopSessionToken())
                    .put("service_running", service != null && service.running())
                    .put("service_stopping", service != null && service.stopping())
                    .put("service_needs_restart", service != null && service.needsRestart())
                    .put("pointer_capture", activity.terminalSurface().hasPointerCapture()));
            } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
        });
        return result.get();
    }

    private boolean visibleControl(MainActivity activity, String text) {
        AtomicBoolean found = new AtomicBoolean();
        runner.runOnMainSync(() -> {
            ArrayList<View> views = new ArrayList<>();
            activity.getWindow().getDecorView().findViewsWithText(views, text, View.FIND_VIEWS_WITH_TEXT);
            for (View view : views) if (view.isShown() && view.isClickable()) found.set(true);
        });
        return found.get();
    }
    private void clickControl(MainActivity activity, String text) {
        runner.runOnMainSync(() -> {
            ArrayList<View> views = new ArrayList<>();
            activity.getWindow().getDecorView().findViewsWithText(views, text, View.FIND_VIEWS_WITH_TEXT);
            for (View view : views) if (view.isShown() && view.isClickable()) { view.performClick(); return; }
            throw new AssertionError("visible Android control absent: " + text);
        });
    }
    private static void await(java.util.function.BooleanSupplier condition, String message, long timeout) {
        long until = SystemClock.elapsedRealtime() + timeout;
        do { if (condition.getAsBoolean()) return; SystemClock.sleep(50); }
        while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError(message);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
