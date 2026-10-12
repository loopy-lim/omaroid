package dev.loopy.desktop;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Ordered, bounded semantic jobs consumed by the session-owned guest action worker. */
public final class DesktopCommands implements AutoCloseable {
    private static final AtomicLong sequence = new AtomicLong(System.currentTimeMillis() * 1000);
    private final Context context;
    private final Path directory;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Consumer<String> error;
    private final GuestCommandErrors guestErrors;
    private final GuestReadySettings<Session> readySettings;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(256));
    private static final class Session {
        final String token;
        final boolean omarchy;
        Session(String token, boolean omarchy) { this.token = token; this.omarchy = omarchy; }
    }
    private volatile Session active;
    private volatile boolean closed;

    public DesktopCommands(Context context, Consumer<String> error) {
        this(context, error, false);
    }
    public static DesktopCommands observingGuestErrors(Context context, Consumer<String> error) {
        return new DesktopCommands(context, error, true);
    }
    private DesktopCommands(Context context, Consumer<String> error, boolean observeGuestErrors) {
        this.context = context.getApplicationContext(); this.error = error;
        directory = context.getFilesDir().toPath().resolve("wayland");
        guestErrors = observeGuestErrors ? new GuestCommandErrors(directory, main, error) : null;
        readySettings = new GuestReadySettings<>(directory, main, this::reapplyScale);
    }
    public void session(String value) {
        session(value, false);
    }
    public synchronized void session(String value, boolean omarchy) {
        if (closed) return;
        Session current = value != null && value.matches("[A-Za-z0-9-]{1,64}") ? new Session(value, omarchy) : null;
        active = current;
        if (guestErrors != null) guestErrors.session(current == null ? null : current.token);
        readySettings.session(current, current != null && current.omarchy ? current.token : null);
    }
    public void launch(String app) { job("launch", "app", app); }
    public boolean androidInside(String component) {
        Session current = active;
        if (current == null || !current.omarchy || component == null || component.length() > 512
                || !component.matches("[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+")) return false;
        return job(current, "android-inside", "component", component);
    }
    public void workspace(String target) { job("workspace", "target", target); }
    public void moveWorkspace(String target) { job("move-workspace", "target", target); }
    public void theme(String name) { job("theme", "name", name); }
    public void modifier(String name) { job("modifier", "name", name); }
    public void edit(String operation) { job("edit", "operation", operation); }
    public void language(boolean korean) {
        Session current = active;
        submit(() -> {
            if (current == null || current != active) return;
            Files.createDirectories(directory);
            Path destination = directory.resolve("language-" + current.token);
            Path temporary = directory.resolve("language-" + current.token + ".new");
            Files.write(temporary, (korean ? "한" : "EN").getBytes(StandardCharsets.UTF_8));
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        });
    }
    public boolean input(String text, int backspaces) {
        final List<String> chunks;
        try {
            if (backspaces < 0 || backspaces > 64) throw new IllegalArgumentException("Invalid deletion count");
            chunks = ImeInputPolicy.chunks(text);
        } catch (IllegalArgumentException invalid) {
            error.accept("입력 내용을 전달하지 못했습니다. 한 번에 64KiB 이하의 올바른 Unicode를 입력해 주세요.");
            return false;
        }
        Session current = active;
        long created = System.nanoTime();
        return submit(() -> {
            List<JSONObject> records = new ArrayList<>();
            for (int i = 0; i < chunks.size(); i++) {
                JSONObject value = new JSONObject(); value.put("action", "input");
                value.put("text", chunks.get(i)); value.put("backspaces", i == 0 ? backspaces : 0);
                records.add(value);
            }
            writeBatch(records, current, created);
        });
    }
    public boolean imeKey(int code) {
        String name = ImeInputPolicy.key(code);
        return name != null && job("ime-key", "key", name);
    }
    public boolean window(String operation) {
        if (!ImeInputPolicy.window(operation)) return false;
        readySettings.scale(operation);
        return job("window", "operation", operation);
    }
    private boolean reapplyScale(Session expected, String operation) {
        return expected != null && expected == active && expected.omarchy
            && job(expected, "window", "operation", operation);
    }
    private boolean job(String action, String key, String value) {
        return job(active, action, key, value);
    }
    private boolean job(Session current, String action, String key, String value) {
        long created = System.nanoTime(); // Capture before the executor: a delayed job cannot adopt a new generation.
        return submit(() -> {
            JSONObject record = new JSONObject(); record.put("action", action); record.put(key, value);
            writeBatch(java.util.Collections.singletonList(record), current, created);
        });
    }
    private void writeBatch(List<JSONObject> records, Session current, long created) throws Exception {
        if (current == null || current != active) return; // Old input may never enter a replacement session.
        Files.createDirectories(directory);
        long pending;
        try (java.util.stream.Stream<Path> paths = Files.list(directory)) {
            pending = paths.filter(path -> path.getFileName().toString().startsWith("command-" + current.token + "-")).count();
        }
        if (pending + records.size() > 256) throw new IllegalStateException("입력 작업이 밀렸습니다. 잠시 기다려 주세요.");
        for (JSONObject record : records) {
            if (current != active) return;
            if (current.omarchy) record.put("created_ns", created);
            Path destination = directory.resolve(String.format(java.util.Locale.ROOT, "command-%s-%016d.json", current.token, sequence.incrementAndGet()));
            Path temporary = directory.resolve(destination.getFileName() + ".new");
            Files.write(temporary, (record.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
    }
    public void query(String type, Consumer<String> result) {
        if (!Arrays.asList("get_tree", "get_workspaces", "get_outputs").contains(type))
            throw new IllegalArgumentException("Unsupported IPC query");
        Session current = active;
        submit(() -> {
            if (current == null) throw new IllegalStateException("세션이 없습니다.");
            try (RuntimeSession session = new RuntimeSession(context)) {
                RuntimeResult response = session.run(Arrays.asList("/usr/bin/env", "SWAYSOCK=/run/loopy/sway-" + current.token + ".sock",
                    "/usr/bin/swaymsg", "-r", "-t", type), 10000);
                if (response.exitCode != 0) throw new IllegalStateException(response.stderr);
                main.post(() -> { if (current == active) result.accept(response.stdout); });
            }
        });
    }
    private interface Task { void run() throws Exception; }
    private boolean submit(Task task) {
        try {
            worker.execute(() -> {
                try { task.run(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                catch (Exception failure) { main.post(() -> error.accept(failure.getMessage())); }
            });
            return true;
        } catch (java.util.concurrent.RejectedExecutionException full) { error.accept("입력 대기열이 가득 찼습니다."); return false; }
    }
    @Override public synchronized void close() {
        closed = true; active = null; readySettings.close();
        if (guestErrors != null) guestErrors.close(); worker.shutdownNow();
    }
}
