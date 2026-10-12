package dev.loopy.desktop;

import java.io.IOException;

/** One writer's packet-scoped admission. Sampling is not a peer-death detection deadline. */
final class AndroidInsideSendGuard {
    /** Only the packet budget creates this fixed diagnostic; ordinary I/O text is untrusted. */
    static final class TimeoutFailure extends IOException {
        private TimeoutFailure() { super("inside-send-timeout"); }
    }
    interface Clock { long millis(); }
    interface Check { void check() throws Exception; }
    private final Clock clock;
    private final Check fast, full;
    private long lastClock = -1, packetStarted, fullAt;
    private boolean active, poisoned;
    AndroidInsideSendGuard(Clock clock, Check fast, Check full) {
        if (clock == null || fast == null || full == null) throw new IllegalArgumentException("inside-send-checks");
        this.clock = clock; this.fast = fast; this.full = full;
    }
    /** Call for every bounded write attempt, including retries after partial writes/EAGAIN/EINTR. */
    void beforeAttempt(int bytes) throws IOException {
        ensureUsable();
        try {
            require(bytes > 0 && bytes <= 65536, "inside-send-chunk");
            long now = sample(); boolean first = !active;
            if (first) { active = true; packetStarted = now; }
            budget(now); fast.check(); now = sample(); budget(now);
            if (first || now - fullAt >= 8) {
                full.check(); now = sample(); budget(now); fullAt = now;
            }
        } catch (Exception failure) { throw poison(failure); }
    }
    /** A successful flush alone retires the packet. Full identity is never reused across packets. */
    void endPacket() throws IOException {
        ensureUsable();
        try {
            require(active, "inside-send-no-packet");
            budget(sample()); fast.check(); budget(sample()); full.check(); budget(sample());
            active = false;
        } catch (Exception failure) { throw poison(failure); }
    }
    /** The caller must report transport/poll errors before any future write or flush. */
    void failed() { poisoned = true; }
    private long sample() throws IOException {
        long now = clock.millis();
        require(now >= 0 && now >= lastClock, "inside-send-clock"); lastClock = now; return now;
    }
    private void budget(long now) throws IOException {
        // Subtraction avoids an absolute-deadline overflow near Long.MAX_VALUE.
        if (now - packetStarted >= 3000) throw new TimeoutFailure();
    }
    private void ensureUsable() throws IOException {
        require(!poisoned, "inside-send-failed");
    }
    private IOException poison(Exception failure) {
        poisoned = true;
        return failure instanceof IOException ? (IOException) failure : new IOException("inside-send-check-failed", failure);
    }
    private static void require(boolean valid, String reason) throws IOException {
        if (!valid) throw new IOException(reason);
    }
}
