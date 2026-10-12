package dev.loopy.desktop;

import java.io.IOException;
import java.nio.ByteBuffer;
import dev.loopy.desktop.AndroidInsideWire.Message;

/** One actor-owned response. Payload bytes remain borrowed and immutable until flush or FD retirement. */
final class AndroidInsidePacketWriter {
    interface Clock { long millis(); }
    interface Sink {
        /** One nonblocking attempt. Zero means retry later, never a successful OS EOF. */
        int write(byte[] bytes, int offset, int length) throws IOException;
        void flush() throws IOException;
    }
    private final Sink sink;
    private Message active;
    private byte[] header, payload;
    private int headerAt, payloadAt;
    private boolean failed, progressed;
    AndroidInsidePacketWriter(Sink sink) {
        if (sink == null) throw new IllegalArgumentException("inside-output"); this.sink = sink;
    }
    void start(Message message) throws IOException {
        if (failed || active != null) throw new IOException("inside-writer-failed");
        byte[] head = AndroidInsideWire.responseHead(message);
        long length = head.length + (message.pixels == null ? 0L : message.pixels.length);
        if (length <= 0 || length > AndroidInsideWire.MAX_RESPONSE_BYTES) throw new IOException("inside-wire-size");
        header = ByteBuffer.allocate(head.length + 4).putInt((int) length).put(head).array();
        payload = message.pixels; headerAt = 0; payloadAt = 0; active = message;
    }
    boolean pending() { return active != null; }
    boolean progressed() { return progressed; }
    boolean sendingFrame() { return active != null && active.frame != null; }
    /** A bounded writable turn; the actor reads client input before calling again. */
    Message burst(Clock clock) throws IOException {
        long started = clock.millis(); Message complete = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            complete = step();
            if (complete != null || !progressed || clock.millis() - started >= 2) break;
        }
        return complete;
    }
    boolean canReportError() { return !failed && active == null; }
    /** Known transport failure forbids future bytes; retain active references until authenticated FD retirement. */
    void failed() { failed = true; }
    /** At most one 64KiB attempt. Final write and full flush are indivisible with respect to client reads. */
    Message step() throws IOException {
        progressed = false;
        if (failed) throw new IOException("inside-writer-failed");
        if (active == null) return null;
        try {
            boolean head = headerAt < header.length;
            byte[] bytes = head ? header : payload; int offset = head ? headerAt : payloadAt;
            int attempted = Math.min(bytes.length - offset, 65536);
            int written = sink.write(bytes, offset, attempted);
            if (written < 0 || written > attempted) throw new IOException("inside-send-eof");
            if (written == 0) return null;
            progressed = true;
            if (head) headerAt += written; else payloadAt += written;
            if (headerAt != header.length || payload != null && payloadAt != payload.length) return null;
            sink.flush(); Message complete = active;
            active = null; header = null; payload = null; return complete;
        } catch (IOException failure) { failed = true; throw failure; }
    }
    /** Caller has shut down/closed the complete authenticated FD; this releases only its CPU stream references. */
    void abandonAfterDisconnect() { failed = true; active = null; header = null; payload = null; }
}
