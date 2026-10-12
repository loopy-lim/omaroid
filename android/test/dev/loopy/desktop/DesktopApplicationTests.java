package dev.loopy.desktop;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Application behavior is proven by files/HTTP, mapped Linux windows and Surface pixels. */
final class DesktopApplicationTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    DesktopApplicationTests(Instrumentation runner) { this.runner = runner; }

    void linuxBrowserLoadsAndEditsWebPage() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence);
             BrowserFixture site = new BrowserFixture(runner.getTargetContext())) {
            desktop.launch("browser");
            JSONObject browser = desktop.waitWindow("browser.py", null, 90000);
            require(browser.getInt("pid") > 0, "Browser window has no Linux PID");
            evidence.put("browser_initial_window", browser);
            evidence.put("browser_process", desktop.process(browser));
            String url = site.url();
            evidence.put("browser_fixture_url", url);
            desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_L, KeyEvent.META_CTRL_ON);
            desktop.text(url); desktop.key(KeyEvent.KEYCODE_ENTER);
            try { site.await("ready", "ok", 30000); }
            catch (Throwable failure) {
                evidence.put("browser_failure_windows", new org.json.JSONArray(desktop.windows()));
                Path request = site.directory.resolve("last_request");
                evidence.put("browser_last_request", Files.exists(request) ? TextFiles.readString(request) : "none");
                java.io.File picture = new java.io.File(runner.getTargetContext().getFilesDir(), "browser-failure-" + desktop.token + ".png");
                SurfacePixels.saveFailureImage(desktop.activity.terminalSurface(), picture);
                evidence.put("browser_failure_image", picture.getName());
                throw failure;
            }
            JSONObject ready = desktop.waitWindow("browser.py", "Loopy Browser Ready", 15000);
            long pixels = desktop.pixels(ready);
            long frames = NativeBridge.frameCount();
            evidence.put("browser_native_keys_before", NativeBridge.diagnostics());
            clickInput(desktop, ready, site.fieldBounds());
            site.await("focus", "true", 10000);
            try (KeyboardDeliveryProbe delivery = new KeyboardDeliveryProbe(desktop.activity)) {
                evidence.put("browser_keys_before", delivery.snapshot());
                desktop.text("loopy-browser-input"); desktop.key(KeyEvent.KEYCODE_ENTER);
                evidence.put("browser_keys_delivery", delivery.snapshot());
            }
            try { site.await("submit", "loopy-browser-input", 15000); }
            catch (Throwable failure) {
                evidence.put("browser_native_keys_after", NativeBridge.diagnostics());
                for (String name : new String[]{"focus", "keys", "input", "submit", "last_request"}) {
                    Path witness = site.directory.resolve(name);
                    evidence.put("browser_failure_" + name, Files.exists(witness) ? TextFiles.readString(witness) : "none");
                }
                java.io.File picture = new java.io.File(runner.getTargetContext().getFilesDir(), "browser-input-failure-" + desktop.token + ".png");
                SurfacePixels.saveFailureImage(desktop.activity.terminalSurface(), picture);
                evidence.put("browser_failure_image", picture.getName());
                throw failure;
            }
            JSONObject submitted = desktop.waitWindow("browser.py", "Loopy Browser Submitted", 15000);
            long until = SystemClock.elapsedRealtime() + 10000;
            while (desktop.pixels(submitted) == pixels
                    && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100);
            require(NativeBridge.frameCount() > frames && desktop.pixels(submitted) != pixels, "browser interaction did not change Android Surface pixels");
            evidence.put("browser_window", submitted);
            evidence.put("browser_process", desktop.process(submitted));
            evidence.put("browser_android_policy", BrowserProcessEvidence.awaitWorkers(submitted.getInt("pid")));
            evidence.put("browser_http_javascript_keyboard", true);
            evidence.put("browser_surface_changed", true);
            desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_T, KeyEvent.META_CTRL_ON);
            JSONObject tab = desktop.waitWindow("browser.py", "새 탭", 15000);
            require(tab.getInt("pid") == submitted.getInt("pid"), "new tab replaced the browser process");
            desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON);
            JSONObject returned = desktop.waitWindow("browser.py", "Loopy Browser Submitted", 15000);
            require(returned.getInt("pid") == submitted.getInt("pid"), "closing a tab lost the existing page");
            evidence.put("browser_tab_shortcuts_preserve_page", true);
        }
    }
    /** Use page-reported layout to click through Android, rather than altering DOM focus. */
    private void clickInput(DesktopTestSession desktop, JSONObject window, JSONObject field) throws Exception {
        JSONObject frame = window.getJSONObject("rect"), client = window.getJSONObject("window_rect");
        double scale = client.getDouble("width") / field.getDouble("innerWidth");
        double toolbar = client.getDouble("height") - field.getDouble("innerHeight") * scale;
        float x = (float) (frame.getDouble("x") + client.getDouble("x") + field.getDouble("x") * scale);
        float y = (float) (frame.getDouble("y") + client.getDouble("y") + toolbar + field.getDouble("y") * scale);
        require(Double.isFinite(scale) && scale > 0 && x >= 0 && y >= 0
            && x < desktop.activity.terminalSurface().getWidth() && y < desktop.activity.terminalSurface().getHeight(),
            "browser input layout is outside Android Surface");
        for (int action : new int[]{MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent.PointerProperties property = new MotionEvent.PointerProperties();
            property.id = 0; property.toolType = MotionEvent.TOOL_TYPE_MOUSE;
            MotionEvent.PointerCoords coord = new MotionEvent.PointerCoords(); coord.x = x; coord.y = y;
            long now = SystemClock.uptimeMillis();
            MotionEvent event = MotionEvent.obtain(now, now, action, 1,
                new MotionEvent.PointerProperties[]{property}, new MotionEvent.PointerCoords[]{coord},
                0, action == MotionEvent.ACTION_DOWN ? MotionEvent.BUTTON_PRIMARY : 0,
                1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
            try { require(runner.getUiAutomation().injectInputEvent(event, true), "Android rejected browser pointer click"); }
            finally { event.recycle(); }
            SystemClock.sleep(60);
        }
        evidence.put("browser_input_click", new JSONObject().put("x", x).put("y", y)
            .put("scope", "synthetic Android mouse, actual Linux HTML field"));
    }
    void guiCodeEditorSavesSharedFile() throws Exception {
        Path file = SharedFilesProvider.directory(runner.getTargetContext()).toPath().resolve("code-proof-" + UUID.randomUUID() + ".py");
        TextFiles.writeString(file, "print('before')\n");
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            desktop.launch("code-ide");
            JSONObject editor = desktop.waitWindow("geany", null, 45000);
            desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_O, KeyEvent.META_CTRL_ON);
            SystemClock.sleep(400);
            desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_L, KeyEvent.META_CTRL_ON);
            desktop.text("/mnt/shared/" + file.getFileName()); desktop.key(KeyEvent.KEYCODE_ENTER);
            editor = desktop.waitWindow("geany", file.getFileName().toString(), 15000);
            long before = desktop.pixels(editor);
            desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON);
            desktop.text("print('loopy-code-saved')\n");
            desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON);
            long until = SystemClock.elapsedRealtime() + 15000;
            while (!TextFiles.readString(file).equals("print('loopy-code-saved')\n") && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100);
            require(TextFiles.readString(file).equals("print('loopy-code-saved')\n"), "GUI code editor did not save shared source file");
            RuntimeResult execution = desktop.guest("/usr/bin/python3", "/mnt/shared/" + file.getFileName());
            require(execution.exitCode == 0 && execution.stdout.equals("loopy-code-saved\n"), "saved code did not execute in Linux");
            require(desktop.pixels(editor) != before,
                "saved code did not reach rendered editor");
            evidence.put("code_editor_window", editor);
            evidence.put("code_editor_process", desktop.process(editor));
            evidence.put("code_shared_file_save_and_execute", true);
        } finally { Files.deleteIfExists(file); }
    }

    void linuxBrowserOpensHttpsSite() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            desktop.launch("browser");
            JSONObject initial = desktop.waitWindow("browser.py", null, 90000);
            long before = desktop.pixels(initial);
            desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_L, KeyEvent.META_CTRL_ON);
            desktop.text("https://example.com/"); desktop.key(KeyEvent.KEYCODE_ENTER);
            JSONObject loaded = desktop.waitWindow("browser.py", "Example Domain", 60000);
            long until = SystemClock.elapsedRealtime() + 10000;
            while (desktop.pixels(loaded) == before && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100);
            require(desktop.pixels(loaded) != before, "HTTPS page did not reach Android Surface");
            evidence.put("https_site", "https://example.com/");
            evidence.put("https_browser_window", loaded);
            evidence.put("https_browser_process", desktop.process(loaded));
            evidence.put("https_android_policy", BrowserProcessEvidence.awaitWorkers(loaded.getInt("pid")));
        }
    }
}
