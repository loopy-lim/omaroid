package dev.loopy.desktop;

import java.io.*;
import java.util.*;

/** Pure grant authority/deadline/packet tests; root executes JVM separately. */
public final class AndroidInsideGrantTests {
    static int checks;
    static final String TOKEN = "0123456789abcdef0123456789abcdef";
    static AndroidInsideGrant fresh() { return new AndroidInsideGrant("session-123", 10330, 91); }
    static AndroidInsideGrant.Request authorized(AndroidInsideGrant grants) {
        return grants.authorize("session-123", 10330, 42, 999, 7, 2000, 42);
    }
    public static void main(String[] ignored) throws Exception {
        authority(); packet(); boundedLifetime(); noWrongAck();
        System.out.println("PASS inside grant: " + checks + " assertions");
    }
    static void authority() throws Exception {
        invalid(() -> new AndroidInsideGrant("bad/token", 10330, 91));
        invalid(() -> new AndroidInsideGrant("session-123", 2000, 91));
        invalid(() -> new AndroidInsideGrant("session-123", 10330, 0));
        AndroidInsideGrant grants = fresh();
        denied(() -> grants.authorize("session-123", 10330, 42, 999, 7, 10330, 42));
        denied(() -> grants.authorize("session-123", 10330, 42, 999, 7, 2000, 43));
        denied(() -> grants.authorize("another-session", 10330, 42, 999, 7, 2000, 42));
        denied(() -> grants.authorize("session-123", 10331, 42, 999, 7, 2000, 42));
        invalid(() -> grants.authorize("session-123", 10330, 42, 0, 7, 2000, 42));
        invalid(() -> grants.authorize("session-123", 10330, 42, 999, 0, 2000, 42));
    }
    static void packet() throws Exception {
        byte[] packet = authorized(fresh()).packet();
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(packet));
        check(in.readInt() == 50 && packet.length == 54, "outer size");
        check(in.readInt() == 0x4c494731 && in.readUnsignedByte() == 1, "grant version");
        int size = in.readUnsignedShort(); byte[] session = new byte[size]; in.readFully(session);
        check(new String(session, java.nio.charset.StandardCharsets.US_ASCII).equals("session-123"), "session");
        check(in.readInt() == 10330 && in.readInt() == 91, "kernel app relay fields");
        check(in.readInt() == 2000 && in.readInt() == 42, "Binder checked shell fields");
        check(in.readLong() == 999 && in.readLong() == 7 && in.read() == -1, "metadata/trailing");
    }
    static void boundedLifetime() throws Exception {
        AndroidInsideGrant grants = fresh(); AndroidInsideGrant.Request request = authorized(grants);
        grants.issue(request, TOKEN, 1000);
        check(grants.pending() == 1 && grants.expire(5999).isEmpty(), "five second bound");
        check(!grants.acknowledge(request, TOKEN, 6000), "deadline ack admitted");
        check(grants.expire(6000).equals(Collections.singletonList(TOKEN)) && grants.pending() == 0, "expiry owns cleanup");
        for (int i = 0; i < 8; i++) grants.issue(request, String.format("%032x", i), 7000);
        invalid(() -> grants.issue(request, "ffffffffffffffffffffffffffffffff", 7000));
        check(grants.clear().size() == 8 && grants.pending() == 0, "retire all originals");
        invalid(() -> grants.issue(request, "not-a-token", 1000));
        invalid(() -> grants.issue(request, TOKEN, -1));
        invalid(() -> grants.issue(request, TOKEN, Long.MAX_VALUE));
    }
    static void noWrongAck() throws Exception {
        AndroidInsideGrant grants = fresh(); AndroidInsideGrant.Request request = authorized(grants);
        grants.issue(request, TOKEN, 1000);
        invalid(() -> grants.issue(request, TOKEN, 1000));
        AndroidInsideGrant.Request other = grants.authorize("session-123", 10330, 43, 1000, 8, 2000, 43);
        check(!grants.acknowledge(other, TOKEN, 1100) && grants.pending() == 1, "foreign shell consumed grant");
        check(!grants.acknowledge(request, "ffffffffffffffffffffffffffffffff", 1100), "unknown token");
        check(grants.acknowledge(request, TOKEN, 1100) && grants.pending() == 0, "exact ack");
        check(!grants.acknowledge(request, TOKEN, 1100), "replayed ack");
        invalid(() -> grants.issue(authorized(fresh()), TOKEN, 1000));
        grants.issue(request, TOKEN, 1000); check(grants.cancel(TOKEN) && grants.pending() == 0, "write failure cleanup");
    }
    interface Throwing { void run() throws Exception; }
    static void invalid(Throwing test) throws Exception {
        try { test.run(); throw new AssertionError("invalid grant admitted"); }
        catch (IllegalArgumentException expected) { checks++; }
    }
    static void denied(Throwing test) throws Exception {
        try { test.run(); throw new AssertionError("foreign caller admitted"); }
        catch (SecurityException expected) { checks++; }
    }
    static void check(boolean value, String reason) { checks++; if (!value) throw new AssertionError(reason); }
}
