package dev.loopy.desktop;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Exact accepted-FD capabilities. Shell birth/generation remain Binder-authorized metadata. */
public final class AndroidInsideWindowRelay {
    public static final long IDLE_TTL_MS = 600000;
    public static final int WINDOW_ID_TRANSACTION = 24, WINDOW_FOCUS_TRANSACTION = 3;
    private final AndroidInsideGrant grants;
    private final Map<String, Capability> active = new LinkedHashMap<>();

    public AndroidInsideWindowRelay(AndroidInsideGrant grants) {
        if (grants == null) throw new IllegalArgumentException("inside-focus-grant");
        this.grants = grants;
    }
    private static final class Capability {
        final int shellPid;
        final long birth, generation;
        long deadline;
        Capability(AndroidInsideGrant.Request request, long now) {
            shellPid = request.shellPid; birth = request.birth; generation = request.generation;
            deadline = now + IDLE_TTL_MS;
        }
        boolean same(AndroidInsideGrant.Request request) {
            return shellPid == request.shellPid && birth == request.birth && generation == request.generation;
        }
    }
    /** Only the original Grant's successful ACK can turn a transferred FD into a capability. */
    public synchronized boolean acknowledge(AndroidInsideGrant.Request request, String token, long now) {
        expire(now);
        if (active.size() >= 8 || active.containsKey(token)) return false;
        if (!grants.acknowledge(request, token, now)) return false;
        active.put(token, new Capability(request, now)); return true;
    }
    public synchronized boolean allowed(String session, int appUid, int shellPid, long birth, long generation,
                                        String token, int actualUid, int actualPid, long now) {
        AndroidInsideGrant.Request request = grants.authorize(session, appUid, shellPid, birth, generation,
            actualUid, actualPid);
        expire(now); Capability capability = active.get(token);
        if (capability == null || !capability.same(request)) return false;
        capability.deadline = now + IDLE_TTL_MS; return true;
    }
    public synchronized boolean release(String session, int appUid, int shellPid, long birth, long generation,
                                        String token, int actualUid, int actualPid, long now) {
        AndroidInsideGrant.Request request = grants.authorize(session, appUid, shellPid, birth, generation,
            actualUid, actualPid);
        expire(now); Capability capability = active.get(token);
        if (capability == null || !capability.same(request)) return false;
        active.remove(token); return true;
    }
    public synchronized int size(long now) { expire(now); return active.size(); }
    public synchronized void clear() { active.clear(); }
    private void expire(long now) {
        if (now < 0 || now > Long.MAX_VALUE - IDLE_TTL_MS) throw new IllegalArgumentException("inside-focus-time");
        Iterator<Capability> values = active.values().iterator();
        while (values.hasNext()) if (now >= values.next().deadline) values.remove();
    }

    /** API36 primary AIDL order, independently matched against this device's actual shell Stub fields. */
    public static boolean transactionsAllowed(int windowId, int focus) {
        return windowId == WINDOW_ID_TRANSACTION && focus == WINDOW_FOCUS_TRANSACTION;
    }
    public static boolean focusReply(int value, int remaining) {
        if ((value != 0 && value != 1) || remaining != 0) throw new IllegalArgumentException("inside-window-reply");
        return value == 1;
    }
    /** Only this unrestricted hidden getter is reflected; both restricted interface methods use Binder. */
    static Object windowSession() throws ReflectiveOperationException {
        Class<?> global = Class.forName("android.view.WindowManagerGlobal");
        // MainActivity's attached window has initialized this cached app session. No shell session fallback.
        Object ownSession = global.getMethod("getWindowSession").invoke(null);
        if (ownSession == null) throw new ReflectiveOperationException("inside-window-session");
        return ownSession;
    }
}
