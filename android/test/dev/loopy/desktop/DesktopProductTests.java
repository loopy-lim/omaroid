package dev.loopy.desktop;

import android.app.Instrumentation;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import java.nio.file.Files;
import java.nio.file.DirectoryStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Product lifecycle and protocol checks; injected events are not physical-device proof. */
final class DesktopProductTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    DesktopProductTests(Instrumentation runner) { this.runner = runner; }

    void keepsGuestAcrossActivityRecreation() throws Exception {
        MainActivity first = openAttached(null);
        MainActivity second = null;
        boolean firstFinished = false;
        try {
            String token = first.desktopSessionToken();
            selectInitialTerminal(first);
            JSONObject foot = waitFoot(token);
            int pid = foot.getInt("pid");
            require(pid > 0, "first terminal has no guest PID");
            runner.runOnMainSync(first::finish); runner.waitForIdleSync();
            firstFinished = true;
            require(NativeBridge.diagnostics().startsWith("running:"), "Activity finish killed service-owned compositor");
            second = openAttached(token);
            require(token.equals(second.desktopSessionToken()), "Activity recreation replaced the Linux session");
            require(waitFoot(token).getInt("pid") == pid, "Activity recreation restarted foot");
            require(second.terminalSurface().hostRunning(), "new Activity did not attach the Surface");
            evidence.put("retained_token", token);
            evidence.put("retained_foot_pid", pid);
            evidence.put("recreated_surface_frames", NativeBridge.frameCount());
        } finally {
            if (second != null) stopAndFinish(second);
            else if (!firstFinished) stopAndFinish(first);
            else {
                runner.getTargetContext().startService(new Intent(runner.getTargetContext(), DesktopSessionService.class)
                    .setAction(DesktopSessionService.ACTION_STOP));
                waitUntil(() -> "stopped".equals(NativeBridge.diagnostics()), 10000, "orphan desktop session did not stop");
            }
        }
    }

    void desktopClipboardRoundTrip() throws Exception {
        clipboardStage("opening-desktop");
        MainActivity activity = openAttached(null);
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData original = null;
        List<SelectionOwner> owners = new ArrayList<>();
        try {
            require(clipboard != null, "Android clipboard unavailable");
            final ClipData[] saved = new ClipData[1];
            runner.runOnMainSync(() -> saved[0] = clipboard.getPrimaryClip());
            original = saved[0];
            String token = activity.desktopSessionToken();
            String display = new String(Files.readAllBytes(ipc().resolve("display-" + token)),
                java.nio.charset.StandardCharsets.UTF_8).trim();
            require(!display.isEmpty(), "nested Wayland display is absent");
            String androidText = "Android → Linux 한글 🙂";
            String linuxText = "Linux → Android 한글 🙂";
            String thirdText = "Android 중간 선택 C";
            clipboardStage("android-first-publish");
            setAndroidText(clipboard, androidText);
            waitGuestText(activity, token, display, androidText);
            clipboardStage("android-first-received");
            SelectionOwner first = new SelectionOwner(runner.getTargetContext(), display, linuxText);
            owners.add(first);
            waitAndroidText(activity, token, clipboard, linuxText, first);
            clipboardStage("guest-first-received");
            setAndroidText(clipboard, androidText); // Android A → guest B → Android A.
            waitGuestText(activity, token, display, androidText);
            clipboardStage("android-recurrence-received");
            setAndroidText(clipboard, thirdText);
            waitGuestText(activity, token, display, thirdText);
            SelectionOwner second = new SelectionOwner(runner.getTargetContext(), display, androidText);
            owners.add(second);
            waitAndroidText(activity, token, clipboard, androidText, second);
            setAndroidText(clipboard, linuxText);
            waitGuestText(activity, token, display, linuxText);
            SelectionOwner third = new SelectionOwner(runner.getTargetContext(), display, androidText);
            owners.add(third);
            waitAndroidText(activity, token, clipboard, androidText, third); // Guest A → Android B → guest A.
            clipboardStage("guest-recurrence-received");
            evidence.put("inner_wayland_display", display);
            evidence.put("clipboard_directions", "both directions and A→B→A recurrence");
        } finally {
            try {
                for (SelectionOwner owner : owners) owner.close();
            } finally {
                try { stopAndFinish(activity); }
                finally {
                    ClipData restore = original;
                    if (clipboard != null) runner.runOnMainSync(() -> {
                        if (restore == null) clipboard.clearPrimaryClip(); else clipboard.setPrimaryClip(restore);
                    });
                }
            }
        }
    }

    private void setAndroidText(ClipboardManager clipboard, String text) {
        runner.runOnMainSync(() -> clipboard.setPrimaryClip(ClipData.newPlainText("test", text)));
    }
    private void waitGuestText(MainActivity activity, String token, String display, String expected) throws Exception {
        long started = SystemClock.elapsedRealtime();
        try {
            waitUntil(() -> {
                try { return expected.equals(guest("/usr/bin/env", "WAYLAND_DISPLAY=" + display,
                    "/usr/bin/wl-paste", "--type", "text", "--no-newline").stdout); }
                catch (Exception error) { return false; }
            }, 15000, "Android selection did not reach inner Sway");
            JSONArray elapsed = evidence.optJSONArray("clipboard_forward_elapsed_ms");
            if (elapsed == null) elapsed = new JSONArray();
            elapsed.put(SystemClock.elapsedRealtime() - started);
            evidence.put("clipboard_forward_elapsed_ms", elapsed);
        } catch (AssertionError failure) {
            JSONObject details = clipboardMetadata(activity, token, display, expected);
            details.put("forward_wait_elapsed_ms", SystemClock.elapsedRealtime() - started);
            evidence.put("clipboard_failure_metadata", details);
            throw new AssertionError("Android selection did not reach inner Sway; " + details);
        }
    }
    private void clipboardStage(String label) throws org.json.JSONException {
        evidence.put("clipboard_stage", label);
        Log.i("LoopyTests", "clipboard " + label);
    }
    private void waitAndroidText(MainActivity activity, String token, ClipboardManager clipboard,
                                 String expected, SelectionOwner owner) throws Exception {
        long started = SystemClock.elapsedRealtime();
        long deadline = started + 15000;
        do {
            if (owner.result.isDone()) {
                RuntimeResult early = owner.result.get();
                JSONObject details = clipboardMetadata(activity, token, owner.display, expected);
                details.put("reverse_wait_elapsed_ms", SystemClock.elapsedRealtime() - started);
                evidence.put("clipboard_failure_metadata", details);
                throw new AssertionError("foreground wl-copy exited before Android observed selection: "
                    + early.exitCode + " " + early.stderr + "; " + details);
            }
            final String[] current = new String[1];
            runner.runOnMainSync(() -> {
                ClipData clip = clipboard.getPrimaryClip();
                current[0] = clip == null || clip.getItemCount() == 0 ? null : String.valueOf(clip.getItemAt(0).getText());
            });
            if (expected.equals(current[0])) {
                JSONArray elapsed = evidence.optJSONArray("clipboard_reverse_elapsed_ms");
                if (elapsed == null) elapsed = new JSONArray();
                elapsed.put(SystemClock.elapsedRealtime() - started);
                evidence.put("clipboard_reverse_elapsed_ms", elapsed);
                return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        JSONObject details = clipboardMetadata(activity, token, owner.display, expected);
        details.put("reverse_wait_elapsed_ms", SystemClock.elapsedRealtime() - started);
        evidence.put("clipboard_failure_metadata", details);
        throw new AssertionError("inner Sway selection did not reach Android clipboard; " + details);
    }
    private JSONObject clipboardMetadata(MainActivity activity, String token, String display, String expected) {
        JSONObject details = new JSONObject();
        try {
            Path guestRecord = ipc().resolve("clip-guest-" + token);
            Path androidRecord = ipc().resolve("clip-android-" + token);
            details.put("activity_focus", activity.hasWindowFocus());
            details.put("guest_record_exists", Files.isRegularFile(guestRecord));
            details.put("guest_record_bytes", Files.isRegularFile(guestRecord) ? Files.size(guestRecord) : -1);
            details.put("guest_record_matches", recordMatches(guestRecord, expected));
            details.put("android_record_exists", Files.isRegularFile(androidRecord));
            details.put("android_record_bytes", Files.isRegularFile(androidRecord) ? Files.size(androidRecord) : -1);
            final boolean[] androidMatches = new boolean[1];
            runner.runOnMainSync(() -> {
                ClipboardManager manager = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData current = manager == null ? null : manager.getPrimaryClip();
                CharSequence value = current == null || current.getItemCount() == 0
                    ? null : current.getItemAt(0).getText();
                androidMatches[0] = value != null && expected.contentEquals(value);
            });
            details.put("android_clip_matches", androidMatches[0]);
            bridgeState(activity, token, expected, details);
            details.put("service_status", activity.terminalStatus());
            try (RuntimeSession probe = new RuntimeSession(runner.getTargetContext())) {
                RuntimeResult selection = probe.run(Arrays.asList("/usr/bin/env", "WAYLAND_DISPLAY=" + display,
                    "/usr/bin/wl-paste", "--type", "text", "--no-newline"), 3000);
                details.put("inner_selection_matches", selection.exitCode == 0 && expected.equals(selection.stdout));
                details.put("inner_selection_read_exit", selection.exitCode);
                details.put("inner_selection_read_timeout", selection.timedOut);
            } catch (Exception unavailable) {
                details.put("inner_selection_probe_error", unavailable.getClass().getSimpleName());
            }
            details.put("owned_clipboard_processes", ownClipboardProcesses());
            RuntimeResult processes = guest("/bin/sh", "-c", "worker=0; paste=0; "
                + "for p in /proc/[0-9]*; do "
                + "read c < \"$p/comm\" 2>/dev/null || continue; "
                + "[ \"$c\" = wl-paste ] && paste=1; "
                + "case \"$c\" in python3*) "
                + "case \"$(tr '\\000' ' ' < \"$p/cmdline\" 2>/dev/null)\" in "
                + "*desktop_clipboard.py*) worker=1;; esac;; esac; done; "
                + "printf 'worker=%s paste=%s' \"$worker\" \"$paste\"");
            details.put("clipboard_processes", processes.exitCode == 0 ? processes.stdout.trim() : "unavailable");
        } catch (Exception unavailable) {
            try { details.put("metadata_error", unavailable.getClass().getSimpleName()); }
            catch (org.json.JSONException impossible) { throw new AssertionError(impossible); }
        }
        return details;
    }
    private static boolean recordMatches(Path path, String expected) {
        try {
            return Files.isRegularFile(path) && Files.size(path) <= DesktopClipboardCodec.MAX_BYTES
                && expected.equals(DesktopClipboardCodec.decode(Files.readAllBytes(path)));
        } catch (Exception unavailable) { return false; }
    }
    private void bridgeState(MainActivity activity, String token, String expected, JSONObject details) {
        runner.runOnMainSync(() -> {
            try {
                java.lang.reflect.Field bridgeField = MainActivity.class.getDeclaredField("desktopClipboard");
                bridgeField.setAccessible(true);
                Object bridge = bridgeField.get(activity);
                for (String name : new String[]{"focused", "listening", "closed"}) {
                    java.lang.reflect.Field value = DesktopClipboardBridge.class.getDeclaredField(name);
                    value.setAccessible(true);
                    details.put("bridge_" + name, value.getBoolean(bridge));
                }
                java.lang.reflect.Field session = DesktopClipboardBridge.class.getDeclaredField("token");
                session.setAccessible(true);
                details.put("bridge_session_matches", token.equals(session.get(bridge)));
                for (String name : new String[]{"lastGuest", "lastAndroid"}) {
                    java.lang.reflect.Field value = DesktopClipboardBridge.class.getDeclaredField(name);
                    value.setAccessible(true);
                    details.put("bridge_" + name + "_matches", expected.equals(value.get(bridge)));
                }
                java.lang.reflect.Field version = DesktopClipboardBridge.class.getDeclaredField("guestVersion");
                version.setAccessible(true);
                details.put("bridge_guest_version_present", version.get(bridge) != null);
                java.lang.reflect.Field origin = DesktopClipboardBridge.class.getDeclaredField("latest");
                origin.setAccessible(true);
                details.put("bridge_latest_origin", String.valueOf(origin.get(bridge)));
            } catch (Exception unavailable) {
                try { details.put("bridge_probe_error", unavailable.getClass().getSimpleName()); }
                catch (org.json.JSONException impossible) { throw new AssertionError(impossible); }
            }
        });
    }
    private JSONArray ownClipboardProcesses() {
        JSONArray found = new JSONArray();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(Paths.get("/proc"))) {
            for (Path entry : entries) {
                if (found.length() >= 12 || !entry.getFileName().toString().matches("[0-9]+")) continue;
                try {
                    String comm = TextFiles.readString(entry.resolve("comm")).trim();
                    boolean python = comm.startsWith("python3");
                    if (!comm.equals("wl-copy") && !comm.equals("cat") && !python) continue;
                    String status = TextFiles.readString(entry.resolve("status"));
                    int uid = -1, parent = -1;
                    for (String line : status.split("\\n")) {
                        if (line.startsWith("Uid:")) uid = Integer.parseInt(line.trim().split("\\s+")[1]);
                        else if (line.startsWith("PPid:")) parent = Integer.parseInt(line.trim().split("\\s+")[1]);
                    }
                    if (uid != android.os.Process.myUid()) continue;
                    String role = comm;
                    if (python) {
                        String args = readPrefix(entry.resolve("cmdline"), 512).replace('\0', ' ');
                        if (!args.contains("desktop_clipboard.py")) continue;
                        role = args.contains(" export") ? "clipboard-export-python" : "clipboard-worker-python";
                    }
                    String wait = TextFiles.readString(entry.resolve("wchan")).trim();
                    JSONObject item = new JSONObject();
                    item.put("pid", Integer.parseInt(entry.getFileName().toString()));
                    item.put("comm", role); item.put("ppid", parent);
                    item.put("wchan", wait.substring(0, Math.min(wait.length(), 64)));
                    found.put(item);
                } catch (Exception inaccessible) { /* A process may exit during the snapshot. */ }
            }
        } catch (Exception unavailable) { /* Process metadata is diagnostic only. */ }
        return found;
    }
    private static String readPrefix(Path path, int limit) throws Exception {
        byte[] data = new byte[limit];
        try (InputStream source = Files.newInputStream(path)) {
            int count = source.read(data);
            return count < 0 ? "" : new String(data, 0, count, StandardCharsets.UTF_8);
        }
    }
    private static final class SelectionOwner implements AutoCloseable {
        final RuntimeSession runtime;
        final String display;
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final Future<RuntimeResult> result;
        SelectionOwner(Context context, String display, String text) {
            runtime = new RuntimeSession(context);
            this.display = display;
            result = worker.submit(() -> runtime.runPersistent(Arrays.asList("/usr/bin/env",
                "WAYLAND_DISPLAY=" + display, "/usr/bin/wl-copy", "--foreground",
                "--type", "text/plain;charset=utf-8", "--", text)));
        }
        @Override public void close() throws Exception {
            runtime.close(); worker.shutdown();
            if (!worker.awaitTermination(5, TimeUnit.SECONDS))
                throw new AssertionError("clipboard owner worker did not stop");
        }
    }

    void desktopUnicodeInput() throws Exception {
        MainActivity activity = openAttached(null);
        try {
            selectInitialTerminal(activity);
            waitFoot(activity.desktopSessionToken());
            String file = "/tmp/loopy-ime-" + System.nanoTime();
            sendAscii("IFS= read -r line; printf '%s' \"$line\" > " + file + "\n");
            String unicode = "한글 입력 🙂";
            final boolean[] accepted = new boolean[1];
            runner.runOnMainSync(() -> {
                accepted[0] = activity.terminalSurface().commitText(unicode);
                accepted[0] &= activity.terminalSurface().commitText("\n");
            });
            require(accepted[0], "Surface rejected IME commitText");
            waitUntil(() -> {
                try { return unicode.equals(guest("/bin/sh", "-c", "cat " + file).stdout); }
                catch (Exception error) { return false; }
            }, 5000, "IME commitText did not reach focused Linux terminal");
            evidence.put("ime_commit_guest_text", unicode);
        } finally { stopAndFinish(activity); }
    }

    private MainActivity openAttached(String retainedToken) throws Exception {
        Intent intent = new Intent(runner.getTargetContext(), MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        MainActivity activity = (MainActivity) runner.startActivitySync(intent);
        runner.runOnMainSync(activity::openDesktop);
        try {
            waitUntil(() -> {
                String token = activity.desktopSessionToken();
                return !token.isEmpty() && Files.isRegularFile(ipc().resolve("ready-" + token))
                    && activity.terminalSurface().hostRunning() && activity.hasWindowFocus()
                    && NativeBridge.frameCount() > 0;
            }, 45000, "service did not attach a ready Sway session");
            if (retainedToken == null) {
                waitUntil(() -> {
                    try { return initialMenuRunning(); }
                    catch (Exception error) { return false; }
                }, 10000, "initial Sway launcher did not start: " + NativeBridge.diagnostics());
                SurfacePixels.awaitDesktopInk(activity.terminalSurface());
            } else {
                require(retainedToken.equals(activity.desktopSessionToken()), "Activity recreation replaced the Linux session");
                waitFoot(retainedToken); // Existing session has a mapped app instead of a new menu.
            }
            return activity;
        } catch (Throwable failure) { stopAndFinish(activity); throw failure; }
    }
    private void stopAndFinish(MainActivity activity) {
        runner.runOnMainSync(activity::stopTerminal);
        waitUntil(() -> "stopped".equals(NativeBridge.diagnostics()), 10000, "desktop session did not stop");
        runner.runOnMainSync(activity::finish); runner.waitForIdleSync();
    }
    private void selectInitialTerminal(MainActivity activity) throws Exception {
        require(activity.terminalSurface().hasFocus(), "desktop Surface lacks keyboard focus");
        runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
    }
    private boolean initialMenuRunning() throws Exception {
        RuntimeResult result = guest("/bin/sh", "-c", "for p in /proc/[0-9]*; do "
            + "read c < \"$p/comm\" 2>/dev/null || continue; "
            + "[ \"$c\" = wmenu ] && exit 0; done; exit 1");
        return result.exitCode == 0;
    }
    private void sendAscii(String text) {
        KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray());
        require(events != null, "Android could not map ASCII test command");
        for (KeyEvent event : events) { runner.sendKeySync(event); SystemClock.sleep(3); }
    }
    private JSONObject waitFoot(String token) throws Exception {
        long end = SystemClock.elapsedRealtime() + 10000;
        do {
            for (JSONObject window : windows(new JSONObject(query(token, "get_tree"))))
                if (window.optString("app_id").equals("loopy-terminal")) return window;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError("real foot window did not map");
    }
    private List<JSONObject> windows(JSONObject node) throws Exception {
        List<JSONObject> result = new java.util.ArrayList<>();
        if (!node.optString("app_id").isEmpty()) result.add(node);
        for (String name : new String[]{"nodes", "floating_nodes"}) {
            JSONArray children = node.optJSONArray(name);
            if (children != null) for (int i = 0; i < children.length(); i++) result.addAll(windows(children.getJSONObject(i)));
        }
        return result;
    }
    private String query(String token, String type) throws Exception {
        return SwayProbe.query(runner.getTargetContext(), token, type, evidence);
    }
    private RuntimeResult guest(String... command) throws Exception {
        try (RuntimeSession session = new RuntimeSession(runner.getTargetContext())) {
            return session.run(Arrays.asList(command), 15000);
        }
    }
    private Path ipc() { return runner.getTargetContext().getFilesDir().toPath().resolve("wayland"); }
    private static void waitUntil(BooleanSupplier condition, long timeout, String message) {
        long end = SystemClock.elapsedRealtime() + timeout;
        do { if (condition.getAsBoolean()) return; SystemClock.sleep(50); }
        while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError(message);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
