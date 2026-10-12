package dev.loopy.desktop;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Real View/InputConnection delivery and Linux WebKit witnesses; synthetic tablet input. */
final class TabletInputTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    private long touchDownTime;
    private volatile String touchPhase = "not-started";
    private final org.json.JSONArray injectedTouch = new org.json.JSONArray();
    TabletInputTests(Instrumentation runner) { this.runner = runner; }

    void imeCompositionDeletionAndLargePasteStayOrdered() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence);
             BrowserFixture site = new BrowserFixture(runner.getTargetContext())) {
            final String[] diagnosticExpected = {null}, diagnosticPhase = {"browser-start"};
            final InputConnection[] connection = {null};
            try {
                openBrowser(desktop, site.url());
                site.await("ready", "ok", 30000);
                String body = "가".repeat(1400) + "😀";
                String expected = "한글😀" + body;
                diagnosticExpected[0] = expected; diagnosticPhase[0] = "large-ime-submit";
                long inputStarted = SystemClock.elapsedRealtime();
                runMain(() -> {
                    connection[0] = desktop.activity.terminalSurface().onCreateInputConnection(new EditorInfo());
                    require(connection[0].setComposingText("한글😀", 1), "IME composition refused");
                    require(connection[0].finishComposingText(), "IME composition did not commit");
                    require(connection[0].commitText(body + "x", 1), "large IME paste refused");
                    require(connection[0].deleteSurroundingText(1, 0), "IME deletion refused");
                    long now = SystemClock.uptimeMillis();
                    require(connection[0].sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0)), "IME Enter refused");
                    require(connection[0].sendKeyEvent(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0)), "IME Enter UP refused");
                });
                String actual = site.await("submit", expected, 45000);
                require(expected.equals(actual), "IME queue changed, truncated or reordered Unicode");
                evidence.put("ime_submit_elapsed_ms", SystemClock.elapsedRealtime() - inputStarted);
                diagnosticPhase[0] = "bulk-input-dom-evidence";
                evidence.put("ime_bulk_passive_dom", bulkInputWitness(site, expected));
                diagnosticPhase[0] = "clear-first-input";
                desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON);
                desktop.key(KeyEvent.KEYCODE_DEL);
                // The fixture reports an empty form value as its explicit default "ok".
                site.await("input", "ok", 10000);
                String direct = "조합😀";
                diagnosticExpected[0] = direct; diagnosticPhase[0] = "direct-composition-enter";
                runMain(() -> {
                    require(connection[0].setComposingText(direct, 1), "direct Enter composition refused");
                    long now = SystemClock.uptimeMillis();
                    require(connection[0].sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0)), "direct composition Enter refused");
                    require(connection[0].sendKeyEvent(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0)), "direct composition Enter UP refused");
                });
                require(direct.equals(site.await("submit", direct, 20000)), "Enter overtook unconfirmed IME composition");
                String replaced = "조합뒤";
                diagnosticExpected[0] = replaced; diagnosticPhase[0] = "native-backspace-then-text";
                runMain(() -> {
                    require(connection[0].deleteSurroundingTextInCodePoints(1, 0), "native emoji Backspace refused");
                    require(connection[0].commitText("뒤", 1), "text after native Backspace refused");
                    long now = SystemClock.uptimeMillis();
                    require(connection[0].sendKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0)), "replacement Enter refused");
                    require(connection[0].sendKeyEvent(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0)), "replacement Enter UP refused");
                });
                require(replaced.equals(site.await("submit", replaced, 20000)), "native Backspace and later IME text changed application order");
                JSONObject browser = desktop.waitWindow("browser.py", "Loopy Browser Submitted", 15000);
                evidence.put("ime_utf8_bytes", actual.getBytes(StandardCharsets.UTF_8).length);
                evidence.put("ime_exact_unicode_and_deletion", true);
                evidence.put("ime_direct_enter_finishes_composition", true);
                evidence.put("ime_native_backspace_then_commit_stays_ordered", true);
                evidence.put("ime_input_api", "real DesktopSurface InputConnection: composing/finish/commit/delete/Enter without waiting between calls");
                evidence.put("ime_browser_process", desktop.process(browser));
                evidence.put("physical_input", false);
                runMain(connection[0]::closeConnection);
            } catch (Exception | AssertionError failure) {
                try {
                    evidence.put("ime_failure_snapshot", imeSnapshot(desktop, site, diagnosticExpected[0], diagnosticPhase[0], connection[0]));
                } catch (Exception | AssertionError diagnosticFailure) {
                    failure.addSuppressed(diagnosticFailure);
                    evidence.put("ime_snapshot_error", diagnosticFailure.getClass().getSimpleName());
                }
                throw failure;
            }
        }
    }

    private JSONObject bulkInputWitness(BrowserFixture site, String expected) throws Exception {
        long until = SystemClock.elapsedRealtime() + 5000;
        int codepoints = expected.codePointCount(0, expected.length());
        do {
            JSONObject value = site.snapshot(expected).optJSONObject("passive_dom");
            if (value != null && value.optInt("value_codepoints", -1) == codepoints
                    && value.getJSONObject("counts").optInt("enter_down") > 0) {
                require(value.getJSONObject("counts").getInt("keydown") < 32,
                    "bulk IME text was delivered as individual character keypresses");
                require("Enter".equals(value.optString("last_code")),
                    "IME Enter did not preserve browser physical key code");
                return value;
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("bulk IME final DOM diagnostic was not published");
    }

    void touchscreenClickScrollAndRightTapReachLinuxBrowser() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence);
             TouchSite site = new TouchSite(runner.getTargetContext())) {
            final org.json.JSONArray delivered = new org.json.JSONArray();
            evidence.put("touchscreen_injected_events", injectedTouch).put("touchscreen_delivered_view_events", delivered)
                .put("touchscreen_browser_witnesses", site.events);
            runMain(() -> desktop.activity.terminalSurface().setOnTouchListener((view, event) -> {
                recordTouch(delivered, event, null); return false;
            }));
            try {
                touchPhase = "browser-ready";
                openBrowser(desktop, site.url());
                site.await("ready", "ok", 30000);
                JSONObject browser = desktop.waitWindow("browser.py", "Loopy Tablet Witness", 15000);
                JSONObject rect = browser.getJSONObject("rect");
                evidence.put("touchscreen_browser_rect", rect);
                float x = rect.getInt("x") + rect.getInt("width") * .35f;
                float y = rect.getInt("y") + rect.getInt("height") * .45f;
                touchPhase = "single-click";
                touch(desktop, MotionEvent.ACTION_DOWN, new float[][]{{x, y}});
                touch(desktop, MotionEvent.ACTION_UP, new float[][]{{x, y}});
                site.await("click", "1", 10000);
                touchPhase = "two-finger-right-click";
                touch(desktop, MotionEvent.ACTION_DOWN, new float[][]{{x, y}});
                touch(desktop, MotionEvent.ACTION_POINTER_DOWN | (1 << 8), new float[][]{{x, y}, {x + 30, y}});
                touch(desktop, MotionEvent.ACTION_POINTER_UP | (1 << 8), new float[][]{{x, y}, {x + 30, y}});
                touch(desktop, MotionEvent.ACTION_UP, new float[][]{{x, y}});
                site.await("right", "ok", 10000);
                long before = desktop.pixels(browser);
                evidence.put("touchscreen_pixels_before_scroll", before);
                touchPhase = "two-finger-scroll";
                float start = rect.getInt("y") + rect.getInt("height") * .75f;
                touch(desktop, MotionEvent.ACTION_DOWN, new float[][]{{x, start}});
                touch(desktop, MotionEvent.ACTION_POINTER_DOWN | (1 << 8), new float[][]{{x, start}, {x + 30, start}});
                touch(desktop, MotionEvent.ACTION_MOVE, new float[][]{{x, start - 150}, {x + 30, start - 150}});
                touch(desktop, MotionEvent.ACTION_POINTER_UP | (1 << 8), new float[][]{{x, start - 150}, {x + 30, start - 150}});
                touch(desktop, MotionEvent.ACTION_UP, new float[][]{{x, start - 150}});
                site.await("scroll", "1", 10000);
                touchPhase = "scroll-pixels";
                long until = SystemClock.elapsedRealtime() + 10000;
                while (desktop.pixels(browser) == before && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100);
                require(desktop.pixels(browser) != before, "touchscreen scroll did not change Linux browser pixels");
                require("1".equals(site.await("click", "1", 1000)), "multi-touch emitted an accidental left click");
                evidence.put("touchscreen_browser_witnesses", site.events);
                evidence.put("touchscreen_browser_click_right_scroll", true);
                evidence.put("touchscreen_browser_process", desktop.process(browser));
                evidence.put("physical_input", false);
            } catch (Exception | AssertionError failure) {
                evidence.put("touchscreen_failure_phase", touchPhase);
                try { evidence.put("touchscreen_failure_snapshot", touchSnapshot(desktop, site)); }
                catch (Exception | AssertionError snapshotFailure) {
                    evidence.put("touchscreen_snapshot_error", snapshotFailure.getClass().getSimpleName());
                }
                throw failure;
            } finally {
                runMain(() -> desktop.activity.terminalSurface().setOnTouchListener(null));
            }
        }
    }

    private JSONObject touchSnapshot(DesktopTestSession desktop, TouchSite site) throws Exception {
        JSONObject result = new JSONObject().put("phase", touchPhase);
        evidence.put("touchscreen_failure_snapshot", result);
        result.put("fixture", site.snapshot()).put("native_status", NativeBridge.diagnostics()).put("native_frames", NativeBridge.frameCount());
        runMain(() -> {
            try {
                DesktopSurface view = desktop.activity.terminalSurface(); int[] location = new int[2]; view.getLocationOnScreen(location);
                result.put("current_token", desktop.activity.desktopSessionToken()).put("fixture_token", desktop.token)
                    .put("status", desktop.activity.terminalStatus()).put("surface_focus", view.hasFocus())
                    .put("window_focus", view.hasWindowFocus()).put("host_running", view.hostRunning())
                    .put("active_full_surface", desktop.activity.activeFullSurface()).put("surface_x", location[0])
                    .put("surface_y", location[1]).put("surface_width", view.getWidth()).put("surface_height", view.getHeight())
                    .put("scroll_speed", InputSettings.load(runner.getTargetContext()).scrollSpeed);
            } catch (org.json.JSONException invalid) { throw new AssertionError(invalid); }
        });
        if (desktop.token.equals(result.optString("current_token"))) try (RuntimeSession runtime = new RuntimeSession(runner.getTargetContext())) {
            for (String query : new String[]{"get_outputs", "get_tree"}) {
                RuntimeResult response = runtime.run(Arrays.asList("/usr/bin/env", "SWAYSOCK=/run/loopy/sway-" + desktop.token + ".sock",
                    "/usr/bin/swaymsg", "-r", "-t", query), 3000);
                result.put(query + "_exit", response.exitCode).put(query + "_timed_out", response.timedOut)
                    .put(query + "_truncated", response.truncated);
                if (response.exitCode != 0 || response.truncated || response.stdout.length() > 65536) continue;
                if (query.equals("get_outputs")) {
                    org.json.JSONArray source = new org.json.JSONArray(response.stdout), outputs = new org.json.JSONArray();
                    for (int i = 0; i < Math.min(16, source.length()); i++) {
                        JSONObject item = source.getJSONObject(i);
                        outputs.put(new JSONObject().put("name", item.optString("name")).put("active", item.optBoolean("active"))
                            .put("scale", item.optDouble("scale")).put("rect", item.optJSONObject("rect")));
                    }
                    result.put("outputs", outputs).put("outputs_snapshot_capped", source.length() > 16);
                }
                else {
                    org.json.JSONArray windows = new org.json.JSONArray();
                    browserWindows(new JSONObject(response.stdout), windows, new int[]{128}, 0); result.put("browser_windows", windows);
                }
            }
        } catch (Exception queryFailure) { result.put("sway_query_error", queryFailure.getClass().getSimpleName()); }
        return result;
    }

    private JSONObject imeSnapshot(DesktopTestSession desktop, BrowserFixture site, String expected,
            String phase, InputConnection cached) throws Exception {
        JSONObject result = new JSONObject().put("phase", phase);
        evidence.put("ime_failure_snapshot", result);
        result.put("fixture", site.snapshot(expected));
        final String[] state = new String[2];
        final boolean[] flags = new boolean[4];
        runMain(() -> {
            state[0] = desktop.activity.desktopSessionToken(); state[1] = desktop.activity.terminalStatus();
            DesktopSurface surface = desktop.activity.terminalSurface();
            flags[0] = surface.hasFocus(); flags[1] = surface.hasWindowFocus(); flags[2] = surface.hostRunning();
            try {
                java.lang.reflect.Field current = DesktopSurface.class.getDeclaredField("connection"); current.setAccessible(true);
                flags[3] = current.get(surface) == cached;
            } catch (ReflectiveOperationException ignored) { }
        });
        result.put("current_token", state[0]).put("fixture_token", desktop.token).put("terminal_status", state[1])
            .put("surface_focus", flags[0]).put("window_focus", flags[1]).put("host_running", flags[2])
            .put("cached_connection_is_current", flags[3]).put("native_status", NativeBridge.diagnostics());
        if (cached instanceof DesktopInputConnection) try {
            java.lang.reflect.Field closed = DesktopInputConnection.class.getDeclaredField("closed"); closed.setAccessible(true);
            result.put("cached_connection_closed", closed.getBoolean(cached));
        } catch (ReflectiveOperationException inspectionFailure) {
            result.put("connection_inspection_error", inspectionFailure.getClass().getSimpleName());
        }
        if (state[0] != null && state[0].matches("[A-Za-z0-9-]{1,64}") && state[0].equals(desktop.token)) {
            Path ipc = runner.getTargetContext().getFilesDir().toPath().resolve("wayland");
            try {
                result.put("guest_command_error", BrowserFixture.snapshotFile(ipc.resolve("error-" + state[0] + ".log"), null, 2048, 256));
            } catch (Exception readFailure) { result.put("guest_error_read_failure", readFailure.getClass().getSimpleName()); }
            Path trace = ipc.resolve("input-trace-" + state[0] + ".json");
            try {
                JSONObject sample = BrowserFixture.snapshotFile(trace, null, 16384, 16384);
                if (sample.optBoolean("exists") && !sample.optBoolean("truncated") && !sample.optBoolean("read_refused"))
                    result.put("input_protocol_trace", new JSONObject(sample.getString("prefix")));
            } catch (Exception readFailure) { result.put("input_trace_read_failure", readFailure.getClass().getSimpleName()); }
            int scanned = 0, pending = 0;
            try (java.util.stream.Stream<Path> paths = Files.list(ipc)) {
                java.util.Iterator<Path> iterator = paths.iterator();
                while (iterator.hasNext() && scanned < 4096) {
                    Path path = iterator.next(); scanned++;
                    if (path.getFileName().toString().matches("command-" + state[0] + "-[0-9]{16}\\.json")) pending++;
                }
                result.put("pending_commands", pending).put("command_scan_truncated", iterator.hasNext());
            } catch (Exception scanFailure) { result.put("command_scan_error", scanFailure.getClass().getSimpleName()); }
            try (RuntimeSession runtime = new RuntimeSession(runner.getTargetContext())) {
                RuntimeResult tree = runtime.run(Arrays.asList("/usr/bin/env", "SWAYSOCK=/run/loopy/sway-" + state[0] + ".sock",
                    "/usr/bin/swaymsg", "-r", "-t", "get_tree"), 3000);
                result.put("tree_exit", tree.exitCode).put("tree_timed_out", tree.timedOut).put("tree_truncated", tree.truncated);
                if (tree.exitCode == 0 && !tree.truncated) {
                    org.json.JSONArray windows = new org.json.JSONArray();
                    browserWindows(new JSONObject(tree.stdout), windows, new int[]{128}, 0); result.put("browser_windows", windows);
                }
            } catch (Exception queryFailure) { result.put("tree_error", queryFailure.getClass().getSimpleName()); }
        } else result.put("guest_snapshot_skipped", "fixture token is no longer current");
        return result;
    }
    private static void browserWindows(JSONObject node, org.json.JSONArray result, int[] budget, int depth) throws Exception {
        if (budget[0]-- <= 0 || depth > 32) return;
        if ("browser.py".equals(node.optString("app_id"))) result.put(new JSONObject().put("id", node.optLong("id"))
            .put("title", node.optString("name")).put("focused", node.optBoolean("focused")).put("visible", node.optBoolean("visible"))
            .put("rect", node.optJSONObject("rect")));
        for (String kind : new String[]{"nodes", "floating_nodes"}) {
            org.json.JSONArray children = node.optJSONArray(kind);
            if (children != null) for (int i = 0; i < children.length() && budget[0] > 0; i++)
                browserWindows(children.getJSONObject(i), result, budget, depth + 1);
        }
    }

    private void runMain(Runnable action) {
        final Throwable[] failure = {null};
        runner.runOnMainSync(() -> { try { action.run(); } catch (Throwable error) { failure[0] = error; } });
        if (failure[0] instanceof Error) throw (Error)failure[0];
        if (failure[0] instanceof RuntimeException) throw (RuntimeException)failure[0];
        if (failure[0] != null) throw new AssertionError("main-thread test action failed", failure[0]);
    }

    private void openBrowser(DesktopTestSession desktop, String url) throws Exception {
        desktop.launch("browser"); desktop.waitWindow("browser.py", null, 90000);
        desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_L, KeyEvent.META_CTRL_ON);
        desktop.text(url); desktop.key(KeyEvent.KEYCODE_ENTER);
    }
    private void touch(DesktopTestSession desktop, int action, float[][] points) {
        final int[] origin = new int[2];
        runMain(() -> desktop.activity.terminalSurface().getLocationOnScreen(origin));
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[points.length];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[points.length];
        for (int i = 0; i < points.length; i++) {
            properties[i] = new MotionEvent.PointerProperties(); properties[i].id = i;
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords(); coords[i].x = points[i][0] + origin[0]; coords[i].y = points[i][1] + origin[1];
        }
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) touchDownTime = now;
        MotionEvent event = MotionEvent.obtain(touchDownTime, now, action, points.length, properties, coords, 0, 0, 1, 1, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            boolean accepted = runner.getUiAutomation().injectInputEvent(event, true);
            recordTouch(injectedTouch, event, accepted);
            require(accepted, "Android rejected touchscreen gesture");
        }
        finally { event.recycle(); }
        SystemClock.sleep(30);
    }

    private void recordTouch(org.json.JSONArray destination, MotionEvent event, Boolean injectionAccepted) {
        if (destination.length() >= 32) return;
        try {
            org.json.JSONArray positions = new org.json.JSONArray();
            for (int i = 0; i < Math.min(8, event.getPointerCount()); i++) positions.put(new JSONObject()
                .put("id", event.getPointerId(i)).put("x", event.getX(i)).put("y", event.getY(i)).put("tool", event.getToolType(i)));
            JSONObject sample = new JSONObject().put("phase", touchPhase).put("action", event.getAction()).put("device", event.getDeviceId())
                .put("source", event.getSource()).put("classification", android.os.Build.VERSION.SDK_INT >= 29 ? event.getClassification() : 0)
                .put("history_samples", event.getHistorySize()).put("event_time", event.getEventTime())
                .put("down_time", event.getDownTime()).put("positions", positions)
                .put("path", injectionAccepted == null ? "delivered-view" : "submitted-injection");
            if (injectionAccepted != null) sample.put("injection_accepted", injectionAccepted);
            destination.put(sample);
        } catch (org.json.JSONException ignored) { }
    }

    private static final class TouchSite implements AutoCloseable {
        final Path directory;
        final String guestDirectory;
        final RuntimeSession runtime;
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final Future<RuntimeResult> process;
        final JSONObject events = new JSONObject();
        TouchSite(android.content.Context context) throws Exception {
            String name = "tablet-touch-" + UUID.randomUUID();
            directory = SharedFilesProvider.directory(context).toPath().resolve(name); Files.createDirectory(directory);
            guestDirectory = "/mnt/shared/" + name;
            TextFiles.writeString(directory.resolve("server.py"), SCRIPT, StandardCharsets.UTF_8);
            runtime = new RuntimeSession(context);
            process = worker.submit(() -> runtime.runPersistent(Arrays.asList("/usr/bin/python3", guestDirectory + "/server.py", guestDirectory)));
        }
        String url() throws Exception {
            long until = SystemClock.elapsedRealtime() + 15000;
            do {
                String port = await("port", null, 15000).trim();
                if (port.matches("[0-9]{1,5}") && Integer.parseInt(port) > 0 && Integer.parseInt(port) <= 65535)
                    return "http://127.0.0.1:" + port;
                SystemClock.sleep(10);
            } while (SystemClock.elapsedRealtime() < until);
            throw new AssertionError("invalid tablet witness port");
        }
        String await(String name, String expected, long timeout) throws Exception {
            long until = SystemClock.elapsedRealtime() + timeout;
            do {
                Path file = directory.resolve(name);
                if (Files.isRegularFile(file)) {
                    String value = TextFiles.readString(file);
                    if (expected == null || expected.equals(value)) { events.put(name, value); return value; }
                }
                if (process.isDone()) throw new AssertionError("tablet HTTP witness exited: " + process.get().stderr);
                SystemClock.sleep(50);
            } while (SystemClock.elapsedRealtime() < until);
            throw new AssertionError("tablet browser did not produce " + name);
        }
        JSONObject snapshot() throws Exception {
            JSONObject result = new JSONObject().put("server_process_done", process.isDone());
            for (String name : new String[]{"ready", "click", "right", "scroll", "wheel", "geometry"})
                result.put(name, BrowserFixture.snapshotFile(directory.resolve(name), null, 2048, 2048));
            return result;
        }
        @Override public void close() throws Exception {
            runtime.close(); worker.shutdownNow();
            try (java.util.stream.Stream<Path> paths = Files.list(directory)) {
                for (Path path : (Iterable<Path>) paths::iterator) Files.deleteIfExists(path);
            }
            Files.deleteIfExists(directory);
        }
        private static final String SCRIPT = String.join("\n",
            "import http.server,pathlib,sys,urllib.parse",
            "root=pathlib.Path(sys.argv[1])",
            "page=b'''<!doctype html><meta charset=utf-8><title>Loopy Tablet Witness</title>",
            "<style>body{margin:0;height:3000px;background:repeating-linear-gradient(#d9e9f3 0px,#d9e9f3 100px,#f3e5d9 100px,#f3e5d9 200px);font:32px sans-serif}</style>",
            "<p>Touchscreen input witness</p><script>let clicks=0;fetch('/ready');",
            "document.addEventListener('click',()=>fetch('/click?value='+String(++clicks)));",
            "document.addEventListener('contextmenu',e=>{e.preventDefault();fetch('/right')});",
            "requestAnimationFrame(()=>fetch('/geometry?value='+encodeURIComponent(JSON.stringify({innerWidth,innerHeight,scrollY,height:document.scrollingElement.scrollHeight}))));",
            "document.addEventListener('wheel',e=>fetch('/wheel?value='+encodeURIComponent(JSON.stringify({x:e.clientX,y:e.clientY,deltaX:e.deltaX,deltaY:e.deltaY,mode:e.deltaMode,scrollY,clicks}))),{passive:true});",
            "addEventListener('scroll',()=>{if(scrollY>20)setTimeout(()=>fetch('/scroll?value='+String(clicks)),150)});</script>'''",
            "class Handler(http.server.BaseHTTPRequestHandler):",
            " def log_message(self,*args):pass",
            " def do_GET(self):",
            "  parsed=urllib.parse.urlsplit(self.path)",
            "  if parsed.path in ('/ready','/click','/right','/scroll','/wheel','/geometry'):",
            "   (root/parsed.path[1:]).write_text(urllib.parse.parse_qs(parsed.query).get('value',['ok'])[0]);body=b'ok'",
            "  else:body=page",
            "  self.send_response(200);self.send_header('Content-Type','text/html; charset=utf-8');self.send_header('Content-Length',str(len(body)));self.end_headers();self.wfile.write(body)",
            "server=http.server.HTTPServer(('127.0.0.1',0),Handler)",
            "(root/'port').write_text(str(server.server_port))",
            "server.serve_forever()") + "\n";
    }
}
