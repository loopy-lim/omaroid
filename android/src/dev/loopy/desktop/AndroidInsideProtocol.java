package dev.loopy.desktop;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Bounded control values shared by the app host and its separately authenticated shell broker. */
public final class AndroidInsideProtocol {
    public static final int VERSION = 1, MAX_CONTROL_BYTES = 4096, RGBA8888 = 1;
    public static final long MAX_FRAME_BYTES = 64L * 1024 * 1024;
    public static final int OWNED_DISPLAY = 1, OBSERVE_TASK = 2, TARGETED_INPUT = 4,
        OWNED_FRAMES = 8, CLEANUP_COMPLETE = 16, RESIZE_DISPLAY = 32, FOCUS_DISPLAY = 64;
    public static final int REQUIRED_CAPABILITIES = 127;
    private static final int MAGIC = 0x4c495031;

    public enum Action {
        OPEN(1), RESIZE(2), FOCUS(3), POINTER_MOVE(4), POINTER_BUTTON(5), KEY(6), RELEASE_ALL(7), CLOSE(8), KEY_REPEAT(9), SCROLL(10), OPEN_ZLIB(11), OPEN_URL(12);
        final int wire;
        Action(int value) { wire = value; }
        public boolean opens() { return this == OPEN || this == OPEN_ZLIB || this == OPEN_URL; }
        static Action from(int value) throws IOException {
            for (Action action : values()) if (action.wire == value) return action;
            throw new IOException("inside-control-action");
        }
    }
    /** Construct from the current exported launcher catalog, never from a guest-supplied UID. */
    public static final class Target {
        public final String component;
        public final int uid;
        public Target(String component, int uid) {
            require(component != null && component.length() <= 512
                && component.matches("[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+"), "inside-component");
            require(uid > 0 && uid != 2000, "inside-target-uid");
            this.component = component; this.uid = uid;
        }
        public boolean same(Target other) {
            return other != null && uid == other.uid && component.equals(other.component);
        }
    }
    /** Adapter admission, not a credential packet. Verify OS peer/birth and capabilities before construction. */
    public static final class BackendIdentity {
        public final int uid, pid, capabilities;
        public final long birth, generation;
        public final Set<Integer> keys;
        public BackendIdentity(int uid, int pid, long birth, long generation, int capabilities, Set<Integer> keys) {
            require(uid == 2000 && pid > 0 && birth > 0 && generation > 0, "inside-shell-peer");
            require(capabilities == REQUIRED_CAPABILITIES, "inside-backend-capabilities");
            require(keys != null && keys.size() <= 256, "inside-key-capabilities");
            HashSet<Integer> copy = new HashSet<>();
            for (Integer key : keys) {
                require(key != null && key > 0 && key <= 767, "inside-key-capabilities"); copy.add(key);
            }
            this.uid = uid; this.pid = pid; this.birth = birth; this.generation = generation;
            this.capabilities = capabilities; this.keys = Collections.unmodifiableSet(copy);
        }
    }
    public static final class Stamp {
        public final String session, window;
        public final long generation;
        public Stamp(String session, String window, long generation) {
            require(session != null && session.matches("[A-Za-z0-9-]{1,64}"), "inside-session");
            require(window != null && window.matches("[0-9a-f]{32}"), "inside-window");
            require(generation > 0, "inside-generation");
            this.session = session; this.window = window; this.generation = generation;
        }
        public boolean same(Stamp other) {
            return other != null && generation == other.generation
                && session.equals(other.session) && window.equals(other.window);
        }
    }
    public static final class Geometry {
        public final long epoch;
        public final int width, height, density;
        public Geometry(long epoch, int width, int height, int density) {
            require(epoch > 0 && width > 0 && width <= 4096 && height > 0 && height <= 4096,
                "inside-geometry");
            require(density >= 72 && density <= 640, "inside-density");
            this.epoch = epoch; this.width = width; this.height = height; this.density = density;
        }
        public boolean same(Geometry other) {
            return other != null && epoch == other.epoch && width == other.width
                && height == other.height && density == other.density;
        }
    }
    public static final class TaskLease {
        public final Stamp stamp;
        public final Target target;
        public final int taskId, displayId;
        public TaskLease(Stamp stamp, Target target, int taskId, int displayId) {
            require(stamp != null && target != null && taskId > 0 && displayId > 0, "inside-task-lease");
            this.stamp = stamp; this.target = target; this.taskId = taskId; this.displayId = displayId;
        }
        public boolean same(TaskLease other) {
            return other != null && stamp.same(other.stamp) && target.same(other.target)
                && taskId == other.taskId && displayId == other.displayId;
        }
    }
    /** Adapter reads the actual task/display immediately before an operation; no cached guest claim. */
    public static final class TaskObservation {
        public final TaskLease task;
        public final int topUid;
        public final boolean visible, running, focused;
        public TaskObservation(TaskLease task, int topUid, boolean visible, boolean running, boolean focused) {
            require(task != null && topUid > 0, "inside-task-observation");
            this.task = task; this.topUid = topUid;
            this.visible = visible; this.running = running; this.focused = focused;
        }
    }
    /** Metadata only. The transport must bind actual payload length and its authenticated source to it. */
    public static final class Frame {
        public final TaskLease task;
        public final Geometry geometry;
        public final long sequence, bytes;
        public final int stride, format;
        public Frame(TaskLease task, Geometry geometry, long sequence, int stride, long bytes, int format) {
            require(task != null && geometry != null && sequence > 0 && format == RGBA8888, "inside-frame");
            require(stride >= (long) geometry.width * 4 && stride <= (long) geometry.width * 4 + 4096,
                "inside-frame-stride");
            require(bytes == (long) stride * geometry.height && bytes <= MAX_FRAME_BYTES, "inside-frame-bytes");
            this.task = task; this.geometry = geometry; this.sequence = sequence;
            this.stride = stride; this.bytes = bytes; this.format = format;
        }
    }
    public static final class Command {
        public final Stamp stamp;
        public final long sequence;
        public final Action action;
        public final Target target;
        public final int taskId, displayId, x, y, code, scrollX, scrollY;
        public final Geometry geometry;
        public final boolean pressed, compact;
        public final String initialUrl;
        Command(Stamp stamp, long sequence, Action action, Target target, int taskId, int displayId,
                Geometry geometry, int x, int y, int code, boolean pressed) {
            this(stamp, sequence, action, target, taskId, displayId, geometry, x, y, code, pressed, 0, 0);
        }
        /** SCROLL axes use signed 1/120 detents; legacy actions retain their exact v1 encoding. */
        Command(Stamp stamp, long sequence, Action action, Target target, int taskId, int displayId,
                Geometry geometry, int x, int y, int code, boolean pressed, int scrollX, int scrollY) {
            this(stamp, sequence, action, target, taskId, displayId, geometry, x, y, code, pressed,
                scrollX, scrollY, null, action == Action.OPEN_ZLIB);
        }
        Command(Stamp stamp, long sequence, Action action, Target target, int taskId, int displayId,
                Geometry geometry, int x, int y, int code, boolean pressed, int scrollX, int scrollY,
                String initialUrl, boolean compact) {
            require(stamp != null && sequence > 0 && action != null && target != null && geometry != null,
                "inside-command");
            boolean empty = taskId == 0 && displayId == 0;
            require(action.opens() ? empty : action == Action.CLOSE ? empty || taskId > 0 && displayId > 0
                : taskId > 0 && displayId > 0, "inside-command-resource");
            if (action == Action.POINTER_MOVE || action == Action.POINTER_BUTTON || action == Action.SCROLL) {
                require(x >= 0 && x < geometry.width && y >= 0 && y < geometry.height, "inside-pointer");
                require(action == Action.POINTER_BUTTON ? code >= 1 && code <= 5 : code == 0 && !pressed,
                    "inside-button");
            } else {
                require(x == 0 && y == 0, "inside-command-coordinate");
                boolean key = action == Action.KEY || action == Action.KEY_REPEAT;
                require(key ? code > 0 && code <= 767 : code == 0, "inside-command-code");
                require(key || action == Action.FOCUS || !pressed, "inside-command-pressed");
                require(action != Action.KEY_REPEAT || pressed, "inside-command-repeat");
            }
            require(action == Action.SCROLL ? (scrollX != 0 || scrollY != 0)
                && scrollX >= -120000 && scrollX <= 120000 && scrollY >= -120000 && scrollY <= 120000
                : scrollX == 0 && scrollY == 0, "inside-scroll");
            if (action == Action.OPEN_URL) AndroidInsideUri.initial(target, initialUrl);
            else require(initialUrl == null && compact == (action == Action.OPEN_ZLIB), "inside-command-uri");
            this.stamp = stamp; this.sequence = sequence; this.action = action; this.target = target;
            this.taskId = taskId; this.displayId = displayId; this.geometry = geometry;
            this.x = x; this.y = y; this.code = code; this.pressed = pressed;
            this.scrollX = scrollX; this.scrollY = scrollY;
            this.initialUrl = initialUrl; this.compact = compact;
        }
    }

    /** One length-delimited control packet; frame bytes use a separate bounded transport. */
    public static byte[] encode(Command value) throws IOException {
        if (value == null) throw new IOException("inside-control-null");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC); out.writeByte(VERSION); out.writeByte(value.action.wire);
            text(out, value.stamp.session); text(out, value.stamp.window);
            out.writeLong(value.stamp.generation); out.writeLong(value.sequence);
            text(out, value.target.component); out.writeInt(value.target.uid);
            out.writeInt(value.taskId); out.writeInt(value.displayId);
            out.writeLong(value.geometry.epoch); out.writeInt(value.geometry.width);
            out.writeInt(value.geometry.height); out.writeInt(value.geometry.density);
            out.writeInt(value.x); out.writeInt(value.y); out.writeInt(value.code);
            out.writeByte(value.pressed ? 1 : 0);
            if (value.action == Action.SCROLL) { out.writeInt(value.scrollX); out.writeInt(value.scrollY); }
            if (value.action == Action.OPEN_URL) { out.writeByte(value.compact ? 1 : 0); text(out, value.initialUrl); }
        }
        require(bytes.size() <= MAX_CONTROL_BYTES, "inside-control-size"); return bytes.toByteArray();
    }
    public static Command decode(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length > MAX_CONTROL_BYTES) throw new IOException("inside-control-size");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readInt() != MAGIC || in.readUnsignedByte() != VERSION) throw new IOException("inside-control-version");
            Action action = Action.from(in.readUnsignedByte());
            String session = text(in, 64), window = text(in, 32);
            Stamp stamp = new Stamp(session, window, in.readLong()); long sequence = in.readLong();
            Target target = new Target(text(in, 512), in.readInt());
            int taskId = in.readInt(), displayId = in.readInt();
            Geometry geometry = new Geometry(in.readLong(), in.readInt(), in.readInt(), in.readInt());
            int x = in.readInt(), y = in.readInt(), code = in.readInt(), pressed = in.readUnsignedByte();
            int scrollX = action == Action.SCROLL ? in.readInt() : 0, scrollY = action == Action.SCROLL ? in.readInt() : 0;
            int compact = action == Action.OPEN_URL ? in.readUnsignedByte() : action == Action.OPEN_ZLIB ? 1 : 0;
            String initialUrl = action == Action.OPEN_URL ? text(in, AndroidInsideUri.MAXIMUM) : null;
            if (pressed > 1 || compact > 1 || in.read() != -1) throw new IOException("inside-control-trailing");
            return new Command(stamp, sequence, action, target, taskId, displayId, geometry, x, y, code,
                pressed == 1, scrollX, scrollY, initialUrl, compact == 1);
        } catch (IllegalArgumentException invalid) { throw new IOException("inside-control-value", invalid); }
    }
    private static void text(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        out.writeShort(bytes.length); out.write(bytes);
    }
    private static String text(DataInputStream in, int maximum) throws IOException {
        int length = in.readUnsignedShort();
        if (length == 0 || length > maximum) throw new IOException("inside-control-text-size");
        byte[] bytes = new byte[length]; in.readFully(bytes);
        for (byte value : bytes) if (value < 33 || value > 126) throw new IOException("inside-control-text");
        return new String(bytes, StandardCharsets.US_ASCII);
    }
    static void require(boolean value, String reason) { if (!value) throw new IllegalArgumentException(reason); }
    private AndroidInsideProtocol() { }
}
