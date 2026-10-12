package dev.loopy.desktop;

import java.io.*;
import java.util.*;
import dev.loopy.desktop.AndroidInsideProtocol.*;
import dev.loopy.desktop.AndroidInsideWire.*;
import dev.loopy.desktop.AndroidInsideWire.Reader;
import dev.loopy.desktop.AndroidInsideWire.Writer;

/** Ordinary-JDK behavior tests; no Android adapter or socket permission claim. */
public final class AndroidInsideWireTests {
    static final Stamp S = new Stamp("session-123", "0123456789abcdef0123456789abcdef", 7);
    static final Target T = new Target("org.example/.Main", 10123);
    static final Geometry G = new Geometry(1, 4, 3, 160);
    static final TaskLease L = new TaskLease(S, T, 42, 9);
    static final TaskObservation O = new TaskObservation(L, T.uid, true, true, true);
    static int checks;
    public static void main(String[] ignored) throws Exception {
        roundTrips(); commandCompatibility(); malformed(); serializedPackets();
        System.out.println("PASS inside wire: " + checks + " assertions");
    }
    static Message round(Message value) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new Writer(bytes).response(value);
        Reader reader = new Reader(new ByteArrayInputStream(bytes.toByteArray()));
        Message decoded = reader.readResponse(); check(reader.readResponse() == null, "trailing packet"); return decoded;
    }
    static void roundTrips() throws Exception {
        BackendIdentity peer = new BackendIdentity(2000, 100, 999, 7, 127, new HashSet<>(Arrays.asList(1, 30, 88)));
        Message hello = round(Message.hello(S.session, 10330, peer));
        check(hello.type == Type.HELLO && hello.appUid == 10330 && hello.backend.keys.equals(peer.keys), "hello fields");
        Message opened = round(Message.opened(O, G, 1));
        check(opened.observation.task.same(L) && opened.requestSequence == 1 && !opened.inputsReleased, "opened authority");
        Message ack = round(Message.ack(O, G, 2, true));
        check(ack.type == Type.ACK && ack.inputsReleased && ack.geometry.same(G), "ack identity");
        byte[] pixels = new byte[48]; Arrays.fill(pixels, (byte) 123);
        Frame f = new Frame(L, G, 1, 16, pixels.length, 1);
        Message frame = round(Message.frame(f, pixels));
        check(frame.frame.task.same(L) && Arrays.equals(frame.pixels, pixels), "frame full payload");
        Message closed = round(Message.closed(S, 42, 9, true, true, true));
        check(closed.type == Type.CLOSED && closed.taskRemoved && closed.displayRemoved && closed.inputsReleased, "closed bits");
        check(round(Message.error(0, ErrorCode.HOST_UNAVAILABLE)).error == ErrorCode.HOST_UNAVAILABLE, "fixed error");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new Writer(bytes).release(new FrameRelease(L, G, 1));
        ClientPacket r = new Reader(new ByteArrayInputStream(bytes.toByteArray())).readClient();
        check(r.command == null && r.release.task.same(L) && r.release.sequence == 1, "release snapshot");
    }
    static void commandCompatibility() throws Exception {
        Command open = new Command(S, 1, Action.OPEN, T, 0, 0, G, 0, 0, 0, false);
        byte[] body = AndroidInsideProtocol.encode(open);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); new Writer(bytes).command(open);
        DataInputStream stream = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        check(stream.readInt() == body.length, "legacy prefix"); byte[] old = new byte[body.length]; stream.readFully(old);
        check(Arrays.equals(old, body), "legacy command bytes changed");
        Command parsed = new Reader(new ByteArrayInputStream(bytes.toByteArray())).readClient().command;
        check(parsed.action == Action.OPEN && parsed.stamp.same(S), "legacy command decode");
        Command scroll = new Command(S, 2, Action.SCROLL, T, 42, 9, G, 1, 2, 0, false, -120, 240);
        parsed = AndroidInsideProtocol.decode(AndroidInsideProtocol.encode(scroll));
        check(parsed.action == Action.SCROLL && parsed.scrollX == -120 && parsed.scrollY == 240, "scroll extension");
        rejected(() -> new Command(S, 2, Action.SCROLL, T, 42, 9, G, 1, 2, 0, false, 120001, 0));
    }
    static void malformed() throws Exception {
        rejected(() -> Message.frame(new Frame(L, G, 1, 16, 48, 1), new byte[47]));
        rejected(() -> new FrameRelease(L, G, 0));
        rejected(() -> new Reader(new ByteArrayInputStream(new byte[] {0, 0})).readClient());
        rejected(() -> new Reader(new ByteArrayInputStream(new byte[] {0, 0, 16, 1})).readClient());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); new Writer(bytes).response(Message.ack(O, G, 1, true));
        byte[] valid = bytes.toByteArray();
        rejected(() -> new Reader(new ByteArrayInputStream(Arrays.copyOf(valid, valid.length - 1))).readResponse());
        byte[] unknown = valid.clone(); unknown[9] = 99;
        rejected(() -> new Reader(new ByteArrayInputStream(unknown)).readResponse());
        byte[] version = valid.clone(); version[8] = 2;
        rejected(() -> new Reader(new ByteArrayInputStream(version)).readResponse());
        byte[] extra = Arrays.copyOf(valid, valid.length + 1); extra[3]++;
        rejected(() -> new Reader(new ByteArrayInputStream(extra)).readResponse());
        ByteArrayOutputStream huge = new ByteArrayOutputStream(); new DataOutputStream(huge).writeInt(Integer.MAX_VALUE);
        rejected(() -> new Reader(new ByteArrayInputStream(huge.toByteArray())).readResponse());
    }
    static void serializedPackets() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); Writer writer = new Writer(bytes);
        final Throwable[] failures = new Throwable[2];
        Thread a = new Thread(() -> { try { for (int i = 1; i <= 40; i++) writer.response(Message.ack(O, G, i, false)); }
            catch (Throwable failure) { failures[0] = failure; } });
        Thread b = new Thread(() -> { try { for (int i = 1; i <= 40; i++) writer.response(Message.frame(new Frame(L, G, i, 16, 48, 1), new byte[48])); }
            catch (Throwable failure) { failures[1] = failure; } });
        a.start(); b.start(); a.join(); b.join(); check(failures[0] == null && failures[1] == null, "writer failure");
        Reader reader = new Reader(new ByteArrayInputStream(bytes.toByteArray())); int count = 0;
        while (reader.readResponse() != null) count++; check(count == 80, "frame/control interleaving");
    }
    interface Throwing { void run() throws Exception; }
    static void rejected(Throwing task) throws Exception {
        try { task.run(); throw new AssertionError("malformed accepted"); }
        catch (IOException | IllegalArgumentException expected) { checks++; }
    }
    static void check(boolean value, String reason) { checks++; if (!value) throw new AssertionError(reason); }
}
