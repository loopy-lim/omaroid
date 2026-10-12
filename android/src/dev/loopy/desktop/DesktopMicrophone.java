package dev.loopy.desktop;

import java.io.IOException;
import java.util.UUID;
import java.util.function.Consumer;

/** Explicit, non-persistent consent owns one recorder and one private source activation. */
final class DesktopMicrophone implements AutoCloseable {
    interface Capture extends AutoCloseable {
        void start() throws Exception;
        boolean allowed();
        int read(byte[] bytes) throws Exception;
        void close();
    }
    interface Endpoint extends AutoCloseable {
        default long captureEpoch() throws Exception { return 1; }
        default void discard() throws Exception { }
        default boolean clean() { return true; }
        int write(byte[] bytes, int count) throws Exception;
        void close();
    }
    interface Factory {
        default boolean allowed() { return true; }
        Endpoint endpoint(String activation) throws Exception;
        Capture capture() throws Exception;
    }
    private final String token;
    private final Factory factory;
    private final Consumer<String> listener;
    private long sequence, pending, generation;
    private boolean closed, enabled;
    private Thread worker;
    private volatile String state = "off";

    DesktopMicrophone(String token, Factory factory, Consumer<String> listener) {
        if (token == null || !token.matches("[A-Za-z0-9-]{1,64}")) throw new IllegalArgumentException("Current session required");
        this.token = token; this.factory = factory; this.listener = listener;
    }
    synchronized long request(String session, boolean visible) {
        pending = 0;
        if (closed || worker != null || !visible || !token.equals(session)) return 0;
        pending = ++sequence;
        return pending;
    }
    synchronized boolean authorize(long ticket, String session, boolean visible, boolean permission) {
        boolean valid = mayAuthorize(ticket, session, visible, permission);
        pending = 0;
        if (!valid) return false;
        enabled = true;
        long owned = ++generation;
        change("starting");
        worker = new Thread(() -> pump(owned), "linux-microphone-input");
        worker.start();
        return true;
    }
    synchronized boolean mayAuthorize(long ticket, String session, boolean visible, boolean permission) {
        return !closed && worker == null && ticket != 0 && ticket == pending
            && token.equals(session) && visible && permission;
    }
    synchronized void cancel(long ticket) { if (ticket != 0 && ticket == pending) pending = 0; }
    synchronized boolean active() { return enabled || worker != null; }
    String state() { return state; }
    synchronized void stop() {
        pending = 0; enabled = false; generation++;
        if (worker != null) { change("stopping"); worker.interrupt(); }
        else change("off");
    }
    @Override public synchronized void close() { closed = true; stop(); }
    boolean awaitStopped(long milliseconds) throws InterruptedException {
        Thread current;
        synchronized (this) { current = worker; }
        if (current != null) current.join(Math.max(1, milliseconds));
        synchronized (this) { return worker == null; }
    }
    private synchronized boolean current(long owned) { return enabled && !closed && generation == owned; }
    private void change(String next) { if (!state.equals(next)) { state = next; listener.accept(next); } }
    private void pump(long owned) {
        Endpoint endpoint = null;
        Capture capture = null;
        long captureEpoch = 0;
        boolean failed = false;
        byte[] bytes = new byte[1920];
        try {
            if (!current(owned)) return;
            endpoint = factory.endpoint(UUID.randomUUID().toString().replace("-", ""));
            if (!current(owned)) return;
            while (current(owned)) {
                if (!factory.allowed()) throw new IOException("Microphone permission unavailable");
                long epoch = endpoint.captureEpoch();
                if (epoch < 0) throw new IOException("Microphone source unavailable");
                if (capture != null && epoch != captureEpoch) {
                    capture.close(); capture = null; captureEpoch = 0;
                    java.util.Arrays.fill(bytes, (byte)0); endpoint.discard();
                }
                if (epoch == 0) {
                    synchronized (this) { if (current(owned)) change("armed"); }
                    Thread.sleep(20); continue;
                }
                if (capture == null) {
                    endpoint.discard();
                    if (!current(owned)) break;
                    capture = factory.capture(); captureEpoch = epoch;
                    synchronized (this) {
                        if (!current(owned)) break;
                        if (endpoint.captureEpoch() != epoch) continue;
                        if (!capture.allowed()) throw new IOException("Microphone permission unavailable");
                        capture.start(); change("recording");
                    }
                }
                if (!capture.allowed()) throw new IOException("Microphone capture unavailable");
                int count = capture.read(bytes);
                if (count < 0 || count > bytes.length || (count & 1) != 0) throw new IOException("Invalid PCM frames");
                if (count == 0) { Thread.sleep(5); continue; }
                synchronized (this) {
                    if (!current(owned)) break;
                    if (endpoint.captureEpoch() != captureEpoch) continue;
                    if (!capture.allowed()) throw new IOException("Microphone capture unavailable");
                    if (endpoint.write(bytes, count) != count) throw new IOException("Microphone transport backpressure");
                }
                java.util.Arrays.fill(bytes, 0, count, (byte)0);
            }
        } catch (Exception unavailable) { failed = current(owned); }
        finally {
            java.util.Arrays.fill(bytes, (byte)0);
            try { if (capture != null) capture.close(); } catch (RuntimeException unavailable) { failed = true; }
            try { if (endpoint != null) endpoint.close(); } catch (RuntimeException unavailable) { failed = true; }
            if (endpoint != null && !endpoint.clean()) failed = true;
            synchronized (this) {
                enabled = false; worker = null;
                change(failed ? "unavailable" : "off");
            }
        }
    }
}
