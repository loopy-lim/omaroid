package dev.loopy.desktop;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import dev.loopy.desktop.AndroidInsideProtocol.*;
import static dev.loopy.desktop.AndroidInsideProtocol.require;

/** One authenticated socket's bounded binary stream. Socket credentials are verified by its owner. */
public final class AndroidInsideWire {
    public static final int RESPONSE_MAGIC = 0x4c495231, RELEASE_MAGIC = 0x4c494131;
    public static final int MAX_RESPONSE_BYTES = (int) AndroidInsideProtocol.MAX_FRAME_BYTES + 4104;
    public enum Type {
        HELLO(1), OPENED(2), ACK(3), FRAME(4), CLOSED(5), ERROR(6), FRAME_ZLIB(7);
        final int wire; Type(int value) { wire = value; }
        static Type from(int value) throws IOException {
            for (Type t : values()) if (t.wire == value) return t;
            throw new IOException("inside-response-type");
        }
    }
    public enum ErrorCode {
        MALFORMED(1), UNAUTHENTICATED(2), SESSION_MISMATCH(3), STALE_SEQUENCE(4), TARGET_UNAVAILABLE(5),
        TASK_MISMATCH(6), GEOMETRY_MISMATCH(7), FOCUS_REQUIRED(8), INPUT_REJECTED(9), FRAME_PENDING(10),
        CLEANUP_PENDING(11), HOST_UNAVAILABLE(12), OPERATION_PENDING(13);
        public final int wire; ErrorCode(int value) { wire = value; }
        static ErrorCode from(int value) throws IOException {
            for (ErrorCode code : values()) if (code.wire == value) return code;
            throw new IOException("inside-error-code");
        }
    }
    public static final class FrameRelease {
        public final TaskLease task; public final Geometry geometry; public final long sequence;
        public FrameRelease(TaskLease task, Geometry geometry, long sequence) {
            require(task != null && geometry != null && sequence > 0, "inside-frame-release");
            this.task = task; this.geometry = geometry; this.sequence = sequence;
        }
    }
    public static final class ClientPacket {
        public final Command command; public final FrameRelease release;
        private ClientPacket(Command command, FrameRelease release) { this.command = command; this.release = release; }
    }
    /** FRAME transfers its byte-array ownership to the writer/reader; do not mutate it during a write. */
    public static final class Message {
        public final Type type; public final String session; public final int appUid;
        public final BackendIdentity backend; public final TaskObservation observation; public final Geometry geometry;
        public final long requestSequence; public final Frame frame; public final byte[] pixels; public final Stamp stamp;
        public final int taskId, displayId; public final boolean taskRemoved, displayRemoved, inputsReleased;
        public final ErrorCode error;
        private Message(Type type, String session, int appUid, BackendIdentity backend, TaskObservation observation,
                Geometry geometry, long sequence, Frame frame, byte[] pixels, Stamp stamp, int taskId, int displayId,
                boolean taskRemoved, boolean displayRemoved, boolean inputsReleased, ErrorCode error) {
            this.type = type; this.session = session; this.appUid = appUid; this.backend = backend;
            this.observation = observation; this.geometry = geometry; this.requestSequence = sequence;
            this.frame = frame; this.pixels = pixels; this.stamp = stamp; this.taskId = taskId; this.displayId = displayId;
            this.taskRemoved = taskRemoved; this.displayRemoved = displayRemoved;
            this.inputsReleased = inputsReleased; this.error = error;
        }
        public static Message hello(String session, int appUid, BackendIdentity peer) {
            require(peer != null && appUid > 0 && appUid != 2000, "inside-hello");
            new Stamp(session, "00000000000000000000000000000000", peer.generation);
            return new Message(Type.HELLO, session, appUid, peer, null, null, 0, null, null, null, 0, 0, false, false, false, null);
        }
        public static Message opened(TaskObservation seen, Geometry geometry, long sequence) {
            return observed(Type.OPENED, seen, geometry, sequence, false);
        }
        public static Message ack(TaskObservation seen, Geometry geometry, long sequence, boolean inputsReleased) {
            return observed(Type.ACK, seen, geometry, sequence, inputsReleased);
        }
        private static Message observed(Type type, TaskObservation seen, Geometry geometry, long sequence, boolean retired) {
            require(seen != null && geometry != null && sequence > 0, "inside-ack");
            return new Message(type, null, 0, null, seen, geometry, sequence, null, null, null, 0, 0, false, false, retired, null);
        }
        public static Message frame(Frame frame, byte[] pixels) {
            require(frame != null && pixels != null && pixels.length == frame.bytes, "inside-frame-payload");
            return new Message(Type.FRAME, null, 0, null, null, null, 0, frame, pixels, null, 0, 0, false, false, false, null);
        }
        public static Message frame(Frame frame, byte[] pixels, boolean compact) {
            require(frame != null && pixels != null && pixels.length == frame.bytes, "inside-frame-payload");
            byte[] packed = compact ? AndroidInsideFrameCodec.deflate(pixels) : null;
            if (packed == null) return frame(frame, pixels);
            return new Message(Type.FRAME_ZLIB, null, 0, null, null, null, 0, frame, packed, null, 0, 0, false, false, false, null);
        }
        public static Message closed(Stamp stamp, int taskId, int displayId, boolean taskRemoved, boolean displayRemoved, boolean inputsReleased) {
            require(stamp != null && (taskId == 0 && displayId == 0 || taskId > 0 && displayId > 0), "inside-closed");
            return new Message(Type.CLOSED, null, 0, null, null, null, 0, null, null, stamp, taskId, displayId,
                taskRemoved, displayRemoved, inputsReleased, null);
        }
        public static Message error(long sequence, ErrorCode error) {
            require(sequence >= 0 && error != null, "inside-error");
            return new Message(Type.ERROR, null, 0, null, null, null, sequence, null, null, null, 0, 0, false, false, false, error);
        }
    }
    /** All users of one stream share this writer; a failed partial packet permanently poisons it. */
    public static final class Writer {
        private final DataOutputStream out; private boolean failed;
        public Writer(OutputStream stream) { require(stream != null, "inside-output"); out = new DataOutputStream(stream); }
        public synchronized void command(Command command) throws IOException { packet(AndroidInsideProtocol.encode(command), null); }
        public synchronized void release(FrameRelease release) throws IOException {
            require(release != null, "inside-release-null");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream meta = new DataOutputStream(bytes);
            meta.writeInt(RELEASE_MAGIC); meta.writeByte(1); lease(meta, release.task); geometry(meta, release.geometry); meta.writeLong(release.sequence);
            require(bytes.size() <= 4096, "inside-release-size"); packet(bytes.toByteArray(), null);
        }
        public synchronized void response(Message message) throws IOException {
            packet(responseHead(message), message.pixels);
        }
        private void packet(byte[] head, byte[] payload) throws IOException {
            if (failed) throw new IOException("inside-writer-failed");
            long length = head.length + (payload == null ? 0L : payload.length);
            if (length <= 0 || length > MAX_RESPONSE_BYTES) throw new IOException("inside-wire-size");
            try { out.writeInt((int) length); out.write(head); if (payload != null) out.write(payload); out.flush(); }
            catch (IOException failure) { failed = true; throw failure; }
        }
    }
    /** Shared exact response header; synchronous and resumable writers keep one encoder. */
    static byte[] responseHead(Message message) throws IOException {
        require(message != null, "inside-response-null"); byte[] metadata = metadata(message);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream head = new DataOutputStream(bytes);
        head.writeInt(RESPONSE_MAGIC); head.writeByte(1); head.writeByte(message.type.wire);
        head.writeShort(metadata.length); head.write(metadata); return bytes.toByteArray();
    }
    /** One reader owner. Malformed/truncated input terminates the connection; never resume mid-packet. */
    public static final class Reader {
        private final DataInputStream in;
        public Reader(InputStream stream) { require(stream != null, "inside-input"); in = new DataInputStream(stream); }
        public ClientPacket readClient() throws IOException {
            int size = size(4096); if (size == -1) return null;
            byte[] bytes = new byte[size]; in.readFully(bytes); DataInputStream body = new DataInputStream(new ByteArrayInputStream(bytes));
            int magic = body.readInt();
            if (magic == 0x4c495031) return new ClientPacket(AndroidInsideProtocol.decode(bytes), null);
            if (magic != RELEASE_MAGIC || body.readUnsignedByte() != 1) throw new IOException("inside-client-version");
            try {
                FrameRelease release = new FrameRelease(lease(body), geometry(body), body.readLong());
                if (body.read() != -1) throw new IOException("inside-release-trailing"); return new ClientPacket(null, release);
            } catch (IllegalArgumentException bad) { throw new IOException("inside-client-value", bad); }
        }
        public Message readResponse() throws IOException {
            int size = size(MAX_RESPONSE_BYTES); if (size == -1) return null;
            if (size < 8 || in.readInt() != RESPONSE_MAGIC || in.readUnsignedByte() != 1) throw new IOException("inside-response-version");
            Type type = Type.from(in.readUnsignedByte()); int length = in.readUnsignedShort();
            if (length == 0 || length > 4096 || length > size - 8) throw new IOException("inside-response-metadata");
            byte[] bytes = new byte[length]; in.readFully(bytes); int payload = size - 8 - length;
            try {
                if (type == Type.FRAME || type == Type.FRAME_ZLIB) {
                    FrameHeader header = new FrameHeader(type, bytes);
                    if (payload != header.payloadBytes) throw new IOException("inside-frame-payload");
                    byte[] pixels = new byte[payload]; in.readFully(pixels);
                    if (type == Type.FRAME_ZLIB) pixels = AndroidInsideFrameCodec.inflate(pixels, (int) header.frame.bytes);
                    return Message.frame(header.frame, pixels);
                }
                Message message = parse(type, bytes);
                if (payload != 0) throw new IOException("inside-response-payload"); return message;
            } catch (IllegalArgumentException bad) { throw new IOException("inside-response-value", bad); }
        }
        private int size(int maximum) throws IOException {
            int first = in.read(); if (first == -1) return -1;
            int value = first << 24 | in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
            if (value < 5 || value > maximum) throw new IOException("inside-wire-size"); return value;
        }
    }
    /** Compressed transport details are consumed here and never escape in a normalized Message. */
    private static final class FrameHeader {
        final Frame frame; final int payloadBytes;
        FrameHeader(Type type, byte[] bytes) throws IOException {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
            frame = new Frame(lease(in), geometry(in), in.readLong(), in.readInt(), in.readLong(), in.readInt());
            long count = type == Type.FRAME_ZLIB ? in.readLong() : frame.bytes;
            if (count <= 0 || count > frame.bytes || type == Type.FRAME_ZLIB && count >= frame.bytes
                    || in.read() != -1) throw new IOException("inside-frame-encoded-size");
            payloadBytes = (int) count;
        }
    }
    private static byte[] metadata(Message value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream out = new DataOutputStream(bytes);
        switch (value.type) {
            case HELLO:
                text(out, value.session); out.writeInt(value.appUid); BackendIdentity p = value.backend;
                out.writeInt(p.uid); out.writeInt(p.pid); out.writeLong(p.birth); out.writeLong(p.generation); out.writeInt(p.capabilities);
                TreeSet<Integer> keys = new TreeSet<>(p.keys); out.writeShort(keys.size()); for (int key : keys) out.writeShort(key); break;
            case OPENED: case ACK:
                observation(out, value.observation); geometry(out, value.geometry); out.writeLong(value.requestSequence);
                out.writeByte(value.inputsReleased ? 1 : 0); break;
            case FRAME: case FRAME_ZLIB:
                Frame f = value.frame; lease(out, f.task); geometry(out, f.geometry); out.writeLong(f.sequence);
                out.writeInt(f.stride); out.writeLong(f.bytes); out.writeInt(f.format);
                if (value.type == Type.FRAME_ZLIB) out.writeLong(value.pixels.length); break;
            case CLOSED:
                stamp(out, value.stamp); out.writeInt(value.taskId); out.writeInt(value.displayId);
                out.writeByte((value.taskRemoved ? 1 : 0) | (value.displayRemoved ? 2 : 0) | (value.inputsReleased ? 4 : 0)); break;
            case ERROR: out.writeLong(value.requestSequence); out.writeByte(value.error.wire); break;
            default: throw new IOException("inside-response-type");
        }
        if (bytes.size() > 4096) throw new IOException("inside-response-metadata"); return bytes.toByteArray();
    }
    private static Message parse(Type type, byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes)); Message message;
        switch (type) {
            case HELLO:
                String session = text(in, 64); int appUid = in.readInt(), uid = in.readInt(), pid = in.readInt();
                long birth = in.readLong(), generation = in.readLong(); int caps = in.readInt(), count = in.readUnsignedShort();
                if (count > 256) throw new IOException("inside-hello-keys"); Set<Integer> keys = new HashSet<>(); int previous = 0;
                for (int n = 0; n < count; n++) { int key = in.readUnsignedShort(); if (key <= previous || key > 767) throw new IOException("inside-hello-keys"); keys.add(key); previous = key; }
                message = Message.hello(session, appUid, new BackendIdentity(uid, pid, birth, generation, caps, keys)); break;
            case OPENED: case ACK:
                TaskObservation seen = observation(in); Geometry g = geometry(in); long seq = in.readLong(); int flag = in.readUnsignedByte();
                if (flag > 1 || type == Type.OPENED && flag != 0) throw new IOException("inside-ack-flags");
                message = type == Type.OPENED ? Message.opened(seen, g, seq) : Message.ack(seen, g, seq, flag == 1); break;
            case CLOSED:
                Stamp owner = stamp(in); int task = in.readInt(), display = in.readInt(), bits = in.readUnsignedByte();
                if ((bits & ~7) != 0) throw new IOException("inside-closed-flags");
                message = Message.closed(owner, task, display, (bits & 1) != 0, (bits & 2) != 0, (bits & 4) != 0); break;
            case ERROR: message = Message.error(in.readLong(), ErrorCode.from(in.readUnsignedByte())); break;
            default: throw new IOException("inside-response-type");
        }
        if (in.read() != -1) throw new IOException("inside-response-trailing"); return message;
    }
    private static void text(DataOutputStream out, String value) throws IOException { byte[] bytes = value.getBytes(StandardCharsets.US_ASCII); out.writeShort(bytes.length); out.write(bytes); }
    private static String text(DataInputStream in, int maximum) throws IOException {
        int n = in.readUnsignedShort(); if (n == 0 || n > maximum) throw new IOException("inside-wire-text");
        byte[] bytes = new byte[n]; in.readFully(bytes); for (byte b : bytes) if (b < 33 || b > 126) throw new IOException("inside-wire-text");
        return new String(bytes, StandardCharsets.US_ASCII);
    }
    private static void stamp(DataOutputStream out, Stamp s) throws IOException { text(out, s.session); text(out, s.window); out.writeLong(s.generation); }
    private static Stamp stamp(DataInputStream in) throws IOException { return new Stamp(text(in, 64), text(in, 32), in.readLong()); }
    private static void lease(DataOutputStream out, TaskLease t) throws IOException { stamp(out, t.stamp); text(out, t.target.component); out.writeInt(t.target.uid); out.writeInt(t.taskId); out.writeInt(t.displayId); }
    private static TaskLease lease(DataInputStream in) throws IOException { return new TaskLease(stamp(in), new Target(text(in, 512), in.readInt()), in.readInt(), in.readInt()); }
    private static void geometry(DataOutputStream out, Geometry g) throws IOException { out.writeLong(g.epoch); out.writeInt(g.width); out.writeInt(g.height); out.writeInt(g.density); }
    private static Geometry geometry(DataInputStream in) throws IOException { return new Geometry(in.readLong(), in.readInt(), in.readInt(), in.readInt()); }
    private static void observation(DataOutputStream out, TaskObservation seen) throws IOException { lease(out, seen.task); out.writeInt(seen.topUid); out.writeByte((seen.visible ? 1 : 0) | (seen.running ? 2 : 0) | (seen.focused ? 4 : 0)); }
    private static TaskObservation observation(DataInputStream in) throws IOException {
        TaskLease t = lease(in); int uid = in.readInt(), bits = in.readUnsignedByte(); if ((bits & ~7) != 0) throw new IOException("inside-observation-flags");
        return new TaskObservation(t, uid, (bits & 1) != 0, (bits & 2) != 0, (bits & 4) != 0);
    }
    private AndroidInsideWire() { }
}
