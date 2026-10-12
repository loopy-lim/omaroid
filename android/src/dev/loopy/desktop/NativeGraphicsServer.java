package dev.loopy.desktop;

import android.content.Context;
import android.os.Looper;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** One optional Android VirGL server. Start and close are called on the session worker. */
public final class NativeGraphicsServer implements AutoCloseable {
    private final ManagedProcess owned;
    private final String guestPath;
    private final String unavailable;
    private final boolean compositorApproved;

    private NativeGraphicsServer(ManagedProcess owned, String guestPath, String unavailable) {
        this(owned, guestPath, unavailable, false);
    }
    private NativeGraphicsServer(ManagedProcess owned, String guestPath, String unavailable, boolean compositorApproved) {
        this.owned = owned; this.guestPath = guestPath; this.unavailable = unavailable;
        this.compositorApproved = compositorApproved;
    }
    public static NativeGraphicsServer start(Context context, String token) {
        ManagedProcess server = null;
        try {
            if (Looper.myLooper() == Looper.getMainLooper())
                throw new IllegalStateException("graphics server must start on the session worker");
            File socket = PathPolicy.hostSocket(context.getFilesDir(), token);
            File executable = new File(context.getApplicationInfo().nativeLibraryDir, "libvirgl_server.so");
            if (!executable.isFile() || !executable.canExecute())
                throw new IOException("packaged VirGL server executable unavailable");
            boolean compositorApproved = approvedCompositor(executable);
            server = new ManagedProcess(socket);
            server.launch(ManagedProcess.builder(executable, socket), 2000);
            return new NativeGraphicsServer(server, "/run/loopy/" + socket.getName(), "", compositorApproved);
        } catch (RuntimeException | IOException unavailable) {
            if (server != null) server.close();
            return new NativeGraphicsServer(server, "", "VirGL 서버 사용 불가: " + concise(unavailable.getMessage()));
        }
    }
    /** A live socket is transport readiness only; the guest must still verify GL pixels. */
    public String guestSocket() { return owned != null && owned.isReady() ? guestPath : ""; }
    /** Start-time package identity only. Guest GL preflight still decides compositor use. */
    public String compositorSocket() { return compositorApproved ? guestSocket() : ""; }
    public String status() { return owned == null ? unavailable : unavailable.isEmpty() ? owned.summary() : unavailable + "\n" + owned.summary(); }
    public boolean terminationConfirmed() { return owned == null || !owned.isAlive(); }
    @Override public void close() { if (owned != null) owned.close(); }

    private static boolean approvedCompositor(File executable) {
        final long limit = 16L * 1024 * 1024;
        final String approved = "794e985096898cc508933d97375dcfd36667eb19c6fa3a7b84785666ff0d1ffa";
        try {
            File absolute = executable.getAbsoluteFile();
            if (!absolute.equals(executable.getCanonicalFile())) return false;
            BasicFileAttributes before = Files.readAttributes(absolute.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!before.isRegularFile() || before.size() < 1 || before.size() > limit) return false;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long count = 0; byte[] buffer = new byte[65536]; int read;
            try (InputStream input = Files.newInputStream(absolute.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                while ((read = input.read(buffer)) != -1) {
                    count += read;
                    if (count > limit) return false;
                    digest.update(buffer, 0, read);
                }
            }
            BasicFileAttributes after = Files.readAttributes(absolute.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!after.isRegularFile() || count != before.size() || before.size() != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !Objects.equals(before.fileKey(), after.fileKey())
                    || !absolute.equals(executable.getCanonicalFile())) return false;
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) {
                hex.append(Character.forDigit((value & 255) >>> 4, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            return approved.contentEquals(hex);
        } catch (IOException | RuntimeException | NoSuchAlgorithmException unavailable) { return false; }
    }

    static final class PathPolicy {
        static String socketName(String token) {
            if (token == null || !token.matches("[A-Za-z0-9-]{1,64}"))
                throw new IllegalArgumentException("invalid desktop session token");
            return "virgl-" + token + ".sock";
        }
        static File hostSocket(File files, String token) throws IOException {
            String name = socketName(token);
            File root = files.getCanonicalFile(), ipc = new File(root, "wayland");
            Files.createDirectories(ipc.toPath());
            if (!ipc.getCanonicalFile().equals(ipc) || !ipc.isDirectory())
                throw new IOException("desktop IPC directory must stay inside app files");
            File socket = new File(ipc, name);
            validateLength(socket);
            return socket;
        }
        static void validateLength(File socket) {
            if (socket.getAbsolutePath().getBytes(StandardCharsets.UTF_8).length > 107)
                throw new IllegalArgumentException("Unix socket path exceeds 107 UTF-8 bytes");
        }
        private PathPolicy() { }
    }

    /** Java-only lifetime boundary; readers keep draining until this owned child exits. */
    static final class ManagedProcess implements AutoCloseable {
        private final File socket, marker;
        private final Object state = new Object(), cleanup = new Object();
        private Process process;
        private ExecutorService readers;
        private Future<ProcessOutput> stdout, stderr;
        private ProcessOutput out, err;
        private boolean claimed, ready, closed;
        private String result = "VirGL 서버 시작 전";

        ManagedProcess(File socket) { this.socket = socket; marker = new File(socket + ".owner"); }
        static ProcessBuilder builder(File executable, File socket) {
            PathPolicy.validateLength(socket);
            ProcessBuilder builder = new ProcessBuilder(executable.getAbsolutePath(), "--no-fork", "--multi-clients",
                "--use-egl-surfaceless", "--use-gles", "--socket-path=" + socket.getAbsolutePath());
            builder.directory(socket.getParentFile());
            builder.environment().clear();
            builder.environment().put("PATH", "/system/bin");
            builder.environment().put("TMPDIR", socket.getParentFile().getAbsolutePath());
            builder.environment().put("VIRGL_LOG_LEVEL", "info");
            return builder;
        }
        boolean launch(ProcessBuilder command, int timeoutMs) {
            boolean acquired = false;
            try {
                synchronized (state) {
                    if (closed || claimed || process != null) return false;
                    if (exists(socket) || exists(marker)) {
                        result = "VirGL 서버 사용 불가 · 같은 토큰의 IPC 경로가 이미 있습니다.";
                        return false;
                    }
                    Files.createFile(marker.toPath()); claimed = true;
                    process = command.start();
                    readers = Executors.newFixedThreadPool(2, task -> {
                        Thread thread = new Thread(task, "loopy-virgl-output"); thread.setDaemon(true); return thread;
                    });
                    stdout = readers.submit(new ProcessOutput(process.getInputStream()));
                    stderr = readers.submit(new ProcessOutput(process.getErrorStream()));
                    process.getOutputStream().close();
                    result = "VirGL 서버 연결 대기";
                }
                long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.min(2000, Math.max(0, timeoutMs)));
                do {
                    synchronized (state) {
                        if (closed || process == null || !process.isAlive()) break;
                        if (exists(socket) && !Files.isSymbolicLink(socket.toPath())) {
                            ready = true; acquired = true;
                            result = "VirGL 전송 소켓 준비 · 실제 GL 화면 검증 대기";
                            return true;
                        }
                    }
                    Thread.sleep(20);
                } while (System.nanoTime() < deadline);
                synchronized (state) { if (!closed) result = "VirGL 서버 시작 실패 · 연결 시간 초과 또는 프로세스 종료"; }
            } catch (InterruptedException cancelled) {
                synchronized (state) { result = "VirGL 서버 시작 취소"; }
                Thread.currentThread().interrupt();
            } catch (RuntimeException | IOException failure) {
                synchronized (state) { result = "VirGL 서버 시작 실패: " + concise(failure.getMessage()); }
            } finally { if (!acquired) close(); }
            return false;
        }
        boolean isAlive() { synchronized (state) { return process != null && process.isAlive(); } }
        boolean isReady() { synchronized (state) { return ready && !closed && process != null && process.isAlive() && exists(socket); } }
        String summary() {
            synchronized (state) {
                String text = result;
                if (ready && !closed && (process == null || !process.isAlive())) text = "VirGL 서버 연결 상실 · GPU 경로 사용 불가";
                if (out != null && out.truncated || err != null && err.truncated) text += " · 출력 제한 적용";
                if (err != null && !err.text.trim().isEmpty()) text += "\n" + concise(err.text);
                return text;
            }
        }
        @Override public void close() {
            synchronized (cleanup) {
                Process child; ExecutorService pool; Future<ProcessOutput> output, errors;
                synchronized (state) {
                    if (closed && !claimed && (process == null || !process.isAlive())) return;
                    closed = true;
                    if (ready) result = "VirGL 서버 종료";
                    ready = false; child = process; pool = readers; output = stdout; errors = stderr;
                }
                // Consume interruption while collecting, then restore it for controller cancellation.
                boolean interrupted = Thread.interrupted();
                try {
                    if (child != null && child.isAlive()) {
                        child.destroy();
                        if (!child.waitFor(500, TimeUnit.MILLISECONDS)) {
                            child.destroyForcibly(); child.waitFor(500, TimeUnit.MILLISECONDS);
                        }
                    }
                } catch (InterruptedException cancellation) {
                    interrupted = true;
                    if (child != null) child.destroyForcibly();
                } finally {
                    boolean exited = child == null || !child.isAlive();
                    if (exited && child != null) {
                        closeStream(child.getInputStream()); closeStream(child.getErrorStream());
                    }
                    // A persistent server's output futures are only collected after termination.
                    ProcessOutput collectedOut = collect(output), collectedErr = collect(errors);
                    if (pool != null) {
                        pool.shutdownNow();
                        try { pool.awaitTermination(200, TimeUnit.MILLISECONDS); }
                        catch (InterruptedException cancellation) { interrupted = true; }
                    }
                    synchronized (state) {
                        out = collectedOut; err = collectedErr;
                        if (claimed && exited) {
                            try {
                                if (child != null) Files.deleteIfExists(socket.toPath());
                                Files.deleteIfExists(marker.toPath());
                            }
                            catch (IOException unavailable) { result += " · IPC 정리 확인 필요"; }
                            claimed = false;
                        } else if (!exited) result = "VirGL 서버 종료 확인 실패 · 소유 경로 보존";
                    }
                    if (interrupted) Thread.currentThread().interrupt();
                }
            }
        }
        private static ProcessOutput collect(Future<ProcessOutput> future) {
            if (future == null) return null;
            try { return future.get(150, TimeUnit.MILLISECONDS); }
            catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); future.cancel(true); return null; }
            catch (Exception unavailable) { future.cancel(true); return null; }
        }
        private static boolean exists(File file) { return Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS); }
        private static void closeStream(InputStream stream) { try { stream.close(); } catch (IOException unavailable) { } }
    }
    private static String concise(String message) {
        if (message == null) return "unknown";
        String text = message.replace('\0',' ').trim();
        return text.length() > 240 ? text.substring(0,240) + "…" : text;
    }
}
