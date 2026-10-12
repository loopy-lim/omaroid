package dev.loopy.desktop;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure Binder-checked grant metadata and bounded local-FD retirement obligations. */
public final class AndroidInsideGrant {
    public final String session;
    public final int appUid, appPid;
    private final Map<String, Issued> issued = new LinkedHashMap<>();
    public AndroidInsideGrant(String session, int appUid, int appPid) {
        check(session != null && session.matches("[A-Za-z0-9-]{1,64}")
            && appUid >= 10000 && appUid < 100000 && appPid > 0);
        this.session = session; this.appUid = appUid; this.appPid = appPid;
    }
    public Request authorize(String requestedSession, int requestedAppUid, int shellPid,
                             long birth, long generation, int actualUid, int actualPid) {
        if (actualUid != 2000 || actualPid != shellPid || shellPid <= 0
            || !session.equals(requestedSession) || requestedAppUid != appUid)
            throw new SecurityException("inside-caller");
        check(birth > 0 && generation > 0);
        return new Request(this, shellPid, birth, generation);
    }
    public static final class Request {
        private final AndroidInsideGrant owner;
        public final int shellPid;
        public final long birth, generation;
        private Request(AndroidInsideGrant owner, int shellPid, long birth, long generation) {
            this.owner = owner; this.shellPid = shellPid; this.birth = birth; this.generation = generation;
        }
        private boolean same(Request other) {
            return other != null && owner == other.owner && shellPid == other.shellPid
                && birth == other.birth && generation == other.generation;
        }
        /** Birth/generation are checked-caller metadata, not an app-side /proc witness. */
        public byte[] packet() {
            try {
                byte[] token = owner.session.getBytes(StandardCharsets.US_ASCII);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(bytes);
                out.writeInt(39 + token.length); out.writeInt(0x4c494731); out.writeByte(1);
                out.writeShort(token.length); out.write(token);
                out.writeInt(owner.appUid); out.writeInt(owner.appPid);
                out.writeInt(2000); out.writeInt(shellPid); out.writeLong(birth); out.writeLong(generation);
                out.flush(); return bytes.toByteArray();
            } catch (IOException impossible) { throw new AssertionError(impossible); }
        }
    }
    private static final class Issued {
        final Request request;
        final long deadline;
        Issued(Request request, long deadline) { this.request = request; this.deadline = deadline; }
    }
    public synchronized void issue(Request request, String token, long now) {
        check(request != null && request.owner == this && validToken(token)
            && now >= 0 && now <= Long.MAX_VALUE - 5000 && issued.size() < 8 && !issued.containsKey(token));
        issued.put(token, new Issued(request, now + 5000));
    }
    public synchronized boolean acknowledge(Request request, String token, long now) {
        check(request != null && request.owner == this && now >= 0);
        Issued value = issued.get(token);
        if (value == null || now >= value.deadline || !value.request.same(request)) return false;
        issued.remove(token); return true;
    }
    /** Caller closes each returned original/dup local FD; expiry cannot revoke the receiver's dup. */
    public synchronized List<String> expire(long now) {
        check(now >= 0); List<String> expired = new ArrayList<>();
        for (Map.Entry<String, Issued> entry : issued.entrySet())
            if (now >= entry.getValue().deadline) expired.add(entry.getKey());
        for (String token : expired) issued.remove(token);
        return expired;
    }
    public synchronized List<String> clear() {
        List<String> tokens = new ArrayList<>(issued.keySet()); issued.clear(); return tokens;
    }
    public synchronized boolean cancel(String token) { return issued.remove(token) != null; }
    public synchronized int pending() { return issued.size(); }
    public static boolean validToken(String token) { return token != null && token.matches("[0-9a-f]{32}"); }
    private static void check(boolean value) { if (!value) throw new IllegalArgumentException("inside-grant"); }
}
