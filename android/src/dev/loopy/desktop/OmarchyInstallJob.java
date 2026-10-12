package dev.loopy.desktop;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** One owned install worker; UI detachment never abandons its source or staging. */
public final class OmarchyInstallJob {
    public enum State { IDLE, RUNNING, CANCELLING, READY, FAILED, CANCELLED }
    public interface Source { InputStream open() throws IOException; }
    /** Observers must return promptly; Android adapters post to the main thread. */
    public interface Listener { void changed(Snapshot snapshot); }
    public static final class Snapshot {
        public final State state;
        public final String message;
        public final int readPercent;
        public final Path installedRoot;
        public final long revision;
        Snapshot(State state, String message, int percent, Path root, long revision) {
            this.state = state; this.message = message; readPercent = percent; installedRoot = root; this.revision = revision;
        }
        public boolean active() { return state == State.RUNNING || state == State.CANCELLING; }
    }
    private final Path files;
    private final ArchRootfsInstaller.Spec spec;
    private final Listener listener;
    private volatile Snapshot snapshot = new Snapshot(State.IDLE, "설치 파일을 선택해 주세요.", 0, null, 0);
    private Thread worker;
    private OwnedSource owned;
    private boolean cancellation;

    public OmarchyInstallJob(Path files, ArchRootfsInstaller.Spec spec, Listener listener) {
        this.files = Objects.requireNonNull(files); this.spec = Objects.requireNonNull(spec);
        this.listener = Objects.requireNonNull(listener);
    }
    public Snapshot snapshot() { return snapshot; }

    public synchronized boolean start(Source source) {
        Objects.requireNonNull(source);
        if (snapshot.active()) return false;
        cancellation = false;
        worker = new Thread(() -> execute(source), "loopy-omarchy-install");
        publish(State.RUNNING, "설치 파일을 여는 중…", 0, null);
        worker.start();
        return true;
    }

    public void cancel() {
        OwnedSource source;
        synchronized (this) {
            if (!snapshot.active() || cancellation) return;
            cancellation = true;
            publish(State.CANCELLING, "설치를 취소하고 임시 파일을 정리하는 중…", snapshot.readPercent, null);
            if (worker != null) worker.interrupt();
            source = owned;
        }
        if (source != null) {
            // Some document providers block read despite Thread.interrupt().
            // Their close runs away from the UI and is idempotent with core cleanup.
            Thread closer = new Thread(() -> {
                try { source.close(); } catch (IOException unavailable) { /* Worker reports the interrupted install. */ }
            }, "loopy-omarchy-cancel");
            closer.setDaemon(true); closer.start();
        }
    }

    private void execute(Source opener) {
        State terminal = State.FAILED;
        String message = "파일을 읽거나 검증하지 못했습니다. 설치 파일을 다시 선택해 주세요.";
        Path installed = null;
        OwnedSource source = null;
        try {
            source = new OwnedSource(Objects.requireNonNull(opener.open(), "document stream"));
            synchronized (this) {
                owned = source;
                if (cancellation) Thread.currentThread().interrupt();
            }
            installed = ArchRootfsInstaller.install(files, source, spec);
            terminal = State.READY;
            message = "Omarchy 설치 완료 · 새 Linux 세션 연결을 준비하고 있습니다.";
        } catch (ArchRootfsInstaller.SpaceRequiredException insufficient) {
            message = "저장 공간이 부족합니다. 여유 공간 " + gib(insufficient.requiredBytes) + "가 필요합니다.";
        } catch (IOException | RuntimeException failure) {
            synchronized (this) {
                if (cancellation && failure.getSuppressed().length == 0) {
                    terminal = State.CANCELLED; message = "설치를 취소했습니다. 파일을 다시 선택할 수 있습니다.";
                } else if (cancellation) {
                    message = "설치 취소 후 파일 정리에 실패했습니다. 저장 공간을 확인해 주세요.";
                }
            }
        } finally {
            if (source != null) try { source.close(); } catch (IOException failure) {
                terminal = State.FAILED; message = "설치 파일을 닫지 못했습니다. 파일 제공 앱을 확인해 주세요.";
            }
            synchronized (this) {
                owned = null; worker = null;
                publish(terminal, message, terminal == State.READY ? 100 : snapshot.readPercent, installed);
            }
        }
    }

    private synchronized void progress(long bytes) {
        if (cancellation || !snapshot.active()) return;
        int percent = (int)Math.min(100, bytes * 100 / spec.archiveBytes);
        if (percent <= snapshot.readPercent) return;
        publish(State.RUNNING, percent == 100 ? "파일을 검증하고 설치를 마무리하는 중…"
            : "설치 파일 읽는 중 · " + percent + "%", percent, null);
    }

    private synchronized void publish(State state, String message, int percent, Path root) {
        snapshot = new Snapshot(state, message, percent, root, snapshot.revision + 1);
        try { listener.changed(snapshot); } catch (RuntimeException detached) { /* State remains available on reattachment. */ }
    }

    public static String gib(long bytes) { return String.format(Locale.ROOT, "%.1f GiB", bytes / (1024.0 * 1024 * 1024)); }

    private final class OwnedSource extends FilterInputStream {
        private final AtomicBoolean closed = new AtomicBoolean();
        private long readBytes;
        OwnedSource(InputStream source) { super(source); }
        @Override public int read() throws IOException {
            byte[] one = new byte[1]; return read(one, 0, 1) == -1 ? -1 : one[0] & 255;
        }
        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (closed.get()) throw new IOException("Selected document stream is closed");
            int count = in.read(buffer, offset, length);
            if (count > 0) { readBytes += count; progress(readBytes); }
            return count;
        }
        @Override public synchronized void close() throws IOException {
            if (closed.compareAndSet(false, true)) in.close();
        }
    }
}
