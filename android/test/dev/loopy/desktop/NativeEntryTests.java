package dev.loopy.desktop;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Direct native entry and built-in handoff are verified independently of companion setup. */
final class NativeEntryTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    NativeEntryTests(Instrumentation runner) { this.runner = runner; }

    void nativeEntryDoesNotStartBuiltInRuntime() throws Exception {
        require("stopped".equals(NativeBridge.diagnostics()), "cold native entry requires idle built-in host");
        NativeDesktopActivity activity = open();
        try {
            runner.waitForIdleSync(); SystemClock.sleep(500);
            require("stopped".equals(NativeBridge.diagnostics()), "native entry started built-in compositor");
            evidence.put("direct_entry_builtin_host", NativeBridge.diagnostics());
            evidence.put("direct_entry_class", activity.getClass().getName());
            require(activity.hasWindowFocus(), "native preparation screen has no focus");
            try (java.io.InputStream input = activity.getAssets().open("loopy-termux-setup.sh")) {
                require(input.read() >= 0, "packaged installer absent");
            }
        } finally { runner.runOnMainSync(activity::finish); }
    }
    void nativePanelReleasesInputAndRetainsBuiltInSession() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            String token = desktop.activity.desktopSessionToken();
            runner.runOnMainSync(() -> NativeTermuxBridge.panel(desktop.activity));
            SystemClock.sleep(750); runner.waitForIdleSync();
            final boolean[] captured = {true};
            runner.runOnMainSync(() -> captured[0] = desktop.activity.terminalSurface().hasPointerCapture());
            require(!captured[0], "native handoff retained built-in pointer capture");
            require(token.equals(desktop.activity.desktopSessionToken()), "native preparation replaced built-in session");
            desktop.query("get_tree");
            runner.runOnMainSync(() -> desktop.activity.startActivity(new Intent(desktop.activity, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
            long until = SystemClock.elapsedRealtime() + 10000;
            while (!desktop.activity.hasWindowFocus() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(50);
            require(desktop.activity.hasWindowFocus(), "return from native preparation did not focus built-in Activity");
            require(token.equals(desktop.activity.desktopSessionToken()), "return restarted built-in Linux");
            require(!NativeTermuxBridge.nativeInputOwner(desktop.activity), "built-in return retained native input ownership");
            evidence.put("handoff_capture_released", true);
            evidence.put("handoff_same_builtin_token", true);
        }
    }
    private NativeDesktopActivity open() {
        return (NativeDesktopActivity) runner.startActivitySync(new Intent(runner.getTargetContext(), NativeDesktopActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
}
