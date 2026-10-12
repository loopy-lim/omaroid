package dev.loopy.desktop;

import android.app.ActivityManager;
import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** A real guest rejection must reach Android controls without releasing pinned Linux. */
final class GuestCommandErrorTests {
    private static final String MESSAGE = "Linux 명령 실행 실패";
    private static final String PRODUCER = "Desktop command failed: ValueError\n";
    private GuestCommandErrorTests() { }

    static void verify(Instrumentation runner, DesktopTestSession desktop, JSONObject evidence) throws Exception {
        MainActivity activity = desktop.activity;
        ActivityManager manager = runner.getTargetContext().getSystemService(ActivityManager.class);
        require(manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_PINNED
            && activity.linuxFocusActive() && desktop.token.equals(activity.desktopSessionToken()),
            "guest failure witness requires this ordinary pinned desktop session");
        Path directory = runner.getTargetContext().getFilesDir().toPath().resolve("wayland");
        Path error = directory.resolve("error-" + desktop.token + ".log");
        JSONObject initial = new JSONObject().put("exists", Files.exists(error, LinkOption.NOFOLLOW_LINKS));
        if (initial.getBoolean("exists")) {
            BasicFileAttributes attributes = Files.readAttributes(error, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            initial.put("bytes", attributes.size()).put("regular", attributes.isRegularFile())
                .put("symlink", attributes.isSymbolicLink()).put("modified", attributes.lastModifiedTime().toMillis());
        }
        evidence.put("guest_execution_error_initial", initial);
        require(!initial.getBoolean("exists"), "preexisting guest error preserved; refusing an ambiguous failure witness");
        JSONObject before = swayIdentity(desktop.token);
        evidence.put("guest_execution_sway_before", before);
        String suffix = String.format(java.util.Locale.ROOT, "%016d",
            ThreadLocalRandom.current().nextLong(8_000_000_000_000_000L, 9_000_000_000_000_000L));
        Path job = directory.resolve("command-" + desktop.token + "-" + suffix + ".json");
        Path temporary = directory.resolve(job.getFileName() + ".new");
        byte[] payload = (new JSONObject().put("action", "input").put("text", "").put("backspaces", 65)
            .toString() + "\n").getBytes(StandardCharsets.UTF_8);
        require(!Files.exists(job, LinkOption.NOFOLLOW_LINKS), "guest witness job id collision");
        boolean ownsTemporary = false, published = false;
        try {
            Files.createFile(temporary); ownsTemporary = true;
            Files.write(temporary, payload, StandardOpenOption.WRITE);
            require(!Files.exists(error, LinkOption.NOFOLLOW_LINKS), "guest error appeared before witness publication");
            require(!Files.exists(job, LinkOption.NOFOLLOW_LINKS), "guest witness job id was claimed before publication");
            Files.move(temporary, job, StandardCopyOption.ATOMIC_MOVE); ownsTemporary = false; published = true;
            evidence.put("guest_execution_invalid_job", job.getFileName().toString());
            await(() -> !Files.exists(job, LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(error, LinkOption.NOFOLLOW_LINKS) && Files.size(error) == PRODUCER.length()
                && PRODUCER.equals(TextFiles.readString(error, StandardCharsets.UTF_8)),
                "real guest worker did not consume and report the invalid deletion job");
            evidence.put("guest_execution_actual_worker_error", TextFiles.readString(error, StandardCharsets.UTF_8).trim());
            await(() -> controlsVisible(runner, activity), "guest execution failure did not reach visible Android controls");
            require(manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_PINNED && activity.linuxFocusActive(),
                "guest execution error silently unpinned Linux");
            require(desktop.token.equals(activity.desktopSessionToken()) && NativeBridge.diagnostics().startsWith("running:"),
                "guest execution error stopped or replaced Linux");
            JSONObject after = identity(Paths.get("/proc", Integer.toString(before.getInt("pid"))), desktop.token);
            require(after != null && before.getString("start_ticks").equals(after.getString("start_ticks")),
                "guest execution error replaced or killed the original Sway process");
            evidence.put("guest_execution_sway_after", after);
            evidence.put("guest_execution_error_visible_status", activity.terminalStatus());
            evidence.put("guest_execution_controls_visible_with_main_focus", true);
            evidence.put("guest_execution_failure_visible_keeps_pin", true);
        } finally {
            try {
                if (ownsTemporary) Files.deleteIfExists(temporary);
                boolean clean = true;
                if (published && Files.exists(job, LinkOption.NOFOLLOW_LINKS)) {
                    clean = Files.isRegularFile(job, LinkOption.NOFOLLOW_LINKS) && Files.size(job) == payload.length
                        && Arrays.equals(payload, Files.readAllBytes(job));
                    if (clean) Files.delete(job); // Never remove a foreign replacement or a preexisting error log.
                }
                evidence.put("guest_execution_owned_job_cleanup", clean && !Files.exists(temporary, LinkOption.NOFOLLOW_LINKS));
                require(clean, "guest witness job changed ownership; foreign replacement preserved");
            } finally {
                runMain(runner, activity::openDesktop);
            }
        }
        await(activity::activeFullSurface, "desktop did not resume after its visible guest error");
        require(manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_PINNED
            && desktop.token.equals(activity.desktopSessionToken()), "resuming guest error controls changed pin or session");
        evidence.put("guest_execution_error_resume_same_pinned_session", true);
    }

    private static boolean controlsVisible(Instrumentation runner, MainActivity activity) {
        final boolean[] visible = {false};
        runMain(runner, () -> {
            View root = activity.getWindow().getDecorView();
            visible[0] = activity.hasWindowFocus() && !activity.activeFullSurface()
                && activity.terminalStatus().contains(MESSAGE) && shown(root, "데스크톱", true)
                && shown(root, "메뉴", true) && shown(root, MESSAGE, false);
        });
        return visible[0];
    }
    private static boolean shown(View root, String text, boolean button) {
        ArrayList<View> views = new ArrayList<>(); root.findViewsWithText(views, text, View.FIND_VIEWS_WITH_TEXT);
        for (View view : views) if (view.isShown() && view instanceof TextView && (!button || view instanceof Button)
            && (button ? text.contentEquals(((TextView)view).getText()) : ((TextView)view).getText().toString().contains(text))) return true;
        return false;
    }
    private static JSONObject swayIdentity(String token) throws Exception {
        JSONObject found = null;
        try (java.nio.file.DirectoryStream<Path> paths = Files.newDirectoryStream(Paths.get("/proc"), "[0-9]*")) {
            for (Path path : paths) {
                JSONObject value;
                try { value = identity(path, token); } catch (java.io.IOException vanishedOrDenied) { continue; }
                if (value == null) continue;
                require(found == null, "multiple Sway processes claim the same desktop token"); found = value;
            }
        }
        require(found != null, "cannot identify the pinned session's original own-UID Sway process");
        return found;
    }
    private static JSONObject identity(Path process, String token) throws Exception {
        if (!"sway".equals(TextFiles.readString(process.resolve("comm")).trim())) return null;
        String status = TextFiles.readString(process.resolve("status")); boolean own = false;
        for (String line : status.split("\n")) if (line.startsWith("Uid:")) {
            String[] ids = line.trim().split("\\s+"); own = ids.length == 5;
            for (int i=1; i<ids.length; i++) own &= Integer.parseInt(ids[i]) == android.os.Process.myUid();
        }
        if (!own) return null;
        byte[] environment = Files.readAllBytes(process.resolve("environ"));
        if (environment.length > 65536 || !("\0" + new String(environment, StandardCharsets.UTF_8)).contains("\0LOOPY_SESSION=" + token + "\0")) return null;
        String stat = TextFiles.readString(process.resolve("stat")); String[] fields = stat.substring(stat.lastIndexOf(')') + 2).split("\\s+");
        require(fields.length >= 20 && fields[19].matches("[0-9]+"), "Sway start identity unavailable");
        return new JSONObject().put("pid", Integer.parseInt(process.getFileName().toString()))
            .put("android_uid", android.os.Process.myUid()).put("start_ticks", fields[19]);
    }
    private static void runMain(Instrumentation runner, Runnable action) {
        final Throwable[] failure = {null};
        runner.runOnMainSync(() -> { try { action.run(); } catch (Throwable error) { failure[0] = error; } });
        if (failure[0] instanceof Error) throw (Error)failure[0];
        if (failure[0] instanceof RuntimeException) throw (RuntimeException)failure[0];
        if (failure[0] != null) throw new AssertionError("main-thread test action failed", failure[0]);
    }
    private static void await(Check check, String message) throws Exception {
        long until = SystemClock.elapsedRealtime() + 12000;
        do { if (check.ready()) return; SystemClock.sleep(100); } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError(message);
    }
    private interface Check { boolean ready() throws Exception; }
}
