package dev.loopy.desktop;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Separates long guest execution and cancellation from the Android UI thread. */
public final class TerminalController implements AutoCloseable {
    public interface Listener { void status(String text); }
    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final ExecutorService preparations = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicLong preparationGeneration = new java.util.concurrent.atomic.AtomicLong();
    private Future<?> preparation;
    private volatile boolean preparing;
    private RuntimeSession active;
    private Future<?> execution;
    private boolean stopping;
    private boolean closed;
    private volatile String desktopToken = "";
    private volatile NativeGraphicsServer graphics;
    private volatile boolean guestExited;

    public String desktopToken() { return desktopToken; }
    public boolean running() { return active != null && !guestExited; }
    public boolean cleanupPending() { return (active != null || graphics != null) && !running(); }
    public boolean stopping() { return stopping; }
    public boolean preparing() { return preparing; }

    public TerminalController(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public void start() { start(DisplayProfile.TERMINAL); }

    public void start(DisplayProfile profile) {
        if (closed || active != null || stopping) return;
        prepare(profile, this::startPrepared, listener::status);
    }

    /** Preparation never closes or replaces the running desktop. Latest request wins. */
    public void prepare(DisplayProfile profile, java.util.function.Consumer<PreparedDesktop> ready,
            java.util.function.Consumer<String> failure) {
        if (closed) return;
        cancelPreparation();
        long generation = preparationGeneration.get();
        preparing = true;
        preparation = preparations.submit(() -> {
            PreparedDesktop candidate = null;
            try {
                candidate = PreparedDesktop.prepare(context, profile);
                if (closed || generation != preparationGeneration.get()) { candidate.close(); return; }
                PreparedDesktop value = candidate;
                main.post(() -> {
                    if (closed || generation != preparationGeneration.get()) { value.close(); return; }
                    preparing = false;
                    ready.accept(value);
                });
            } catch (Exception | LinkageError error) {
                if (candidate != null) candidate.close();
                main.post(() -> {
                    if (!closed && generation == preparationGeneration.get()) {
                        preparing = false;
                        failure.accept("Linux 준비 오류: " + error.getMessage());
                    }
                });
            }
        });
    }

    public void cancelPreparation() {
        preparationGeneration.incrementAndGet(); preparing = false;
        if (preparation != null) preparation.cancel(true);
        preparation = null;
    }

    void startPrepared(PreparedDesktop prepared) {
        if (closed || active != null || stopping) { prepared.close(); return; }
        RuntimeSession session = prepared.session;
        DisplayProfile profile = prepared.profile;
        active = session;
        guestExited = false;
        desktopToken = prepared.token;
        listener.status("Linux " + profile.label + "을 여는 중…");
        checkFirstFrame(session, profile);
        execution = workers.submit(() -> {
            String message;
            NativeGraphicsServer server = null;
            try {
                if (profile.isDesktop()) {
                    server = NativeGraphicsServer.start(context, prepared.token);
                    graphics = server;
                }
                RuntimeResult result = prepared.runPersistent(server);
                guestExited = true;
                message = result.exitCode == 0 ? profile.label + " 종료" : profile.label + " 오류 (" + result.exitCode + "): " + result.stderr;
            } catch (Exception error) { message = profile.label + " 오류: " + error.getMessage(); }
            finally {
                if (server != null) server.close();
                if (graphics == server && (server == null || server.terminationConfirmed())) graphics = null;
            }
            boolean collected = true;
            try {
                session.close();
                guestExited = true;
                if (server != null && !server.terminationConfirmed()) {
                    server.close();
                    if (!server.terminationConfirmed()) throw new IllegalStateException("VirGL 서버 종료 확인 실패");
                }
                if (graphics == server && (server == null || server.terminationConfirmed())) graphics = null;
            }
            catch (Exception error) { collected = false; message = "Linux 종료 확인 오류: " + error.getMessage(); }
            String status = message;
            boolean exited = collected;
            main.post(() -> {
                if (active == session) {
                    if (exited) { active = null; desktopToken = ""; }
                    listener.status(status);
                }
            });
        });
    }

    private void checkFirstFrame(RuntimeSession session, DisplayProfile profile) {
        if (closed || active != session || guestExited) return;
        if (NativeBridge.frameCount() > 0) listener.status(profile.isDesktop()
            ? "데스크톱 실행 중 · Ctrl+Alt+Space 앱 · Ctrl+Alt+Enter 터미널 · Ctrl+Alt+1..9 작업공간"
            : "터미널 실행 중 · 키보드 입력과 텍스트 복사·붙여넣기");
        else main.postDelayed(() -> checkFirstFrame(session, profile), 100);
    }

    public void stop() {
        stopAsync(() -> { }, () -> { });
    }

    /** Cleanup runs off the UI thread, after this guest's supervisor has exited. */
    public void stopAsync(Runnable cleanup, Runnable finished) {
        cancelPreparation();
        if (stopping) return;
        RuntimeSession session = active;
        Future<?> job = execution;
        active = null;
        execution = null;
        stopping = true;
        workers.execute(() -> {
            String failure = null;
            try {
                if (session != null) { session.close(); guestExited = true; }
                NativeGraphicsServer server = graphics;
                if (server != null) {
                    server.close();
                    if (!server.terminationConfirmed()) throw new IllegalStateException("VirGL 서버 종료 확인 실패");
                    if (graphics == server) graphics = null;
                }
                if (job != null) job.get(6, TimeUnit.SECONDS);
                cleanup.run();
            } catch (Exception error) {
                failure = "Linux 종료 확인 오류: " + error.getMessage();
            }
            String outcome = failure;
            main.post(() -> {
                stopping = false;
                if (outcome != null) {
                    active = session; execution = job;
                    listener.status(outcome);
                } else desktopToken = "";
                finished.run();
            });
        });
    }

    @Override public void close() {
        if (closed) return;
        stop();
        closed = true;
        preparations.shutdownNow();
        workers.shutdown();
    }
}
