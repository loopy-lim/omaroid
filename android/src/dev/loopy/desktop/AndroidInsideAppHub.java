package dev.loopy.desktop;

import android.content.Context;
import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/** App-UID listener; Binder passes an accepted FD to the explicitly activated shell broker. */
public final class AndroidInsideAppHub {
    private static final Object LOCK = new Object();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static Hub active;
    private AndroidInsideAppHub() { }

    /** Stop new admissions, retaining active focus grants until owned actor retirement is proven. */
    static void quiesce(String session) {
        synchronized (LOCK) {
            if (active != null && active.grants.session.equals(session)) active.admitting = false;
        }
    }

    public static void active(Context context, String session) throws IOException {
        synchronized (LOCK) {
            if (active != null && !active.closed && session != null && active.grants.session.equals(session)) return;
            if (active != null) { active.close(); active = null; }
            if (session == null) return;
            if (context == null || context.getApplicationInfo().uid != Process.myUid())
                throw new IOException("inside-hub-context");
            try {
                active = new Hub(session); active.start();
            } catch (IllegalArgumentException invalid) {
                active = null; throw new IOException("inside-hub-session", invalid);
            }
        }
    }
    static Bundle take(String session, int appUid, int shellPid, long birth, long generation,
                       int actualUid, int actualPid) {
        caller(shellPid, actualUid, actualPid);
        synchronized (LOCK) {
            Hub hub = active;
            if (hub == null || !hub.grants.session.equals(session) || hub.grants.appUid != appUid)
                return error("HOST_UNAVAILABLE");
            if (!hub.admitting) return null;
            AndroidInsideGrant.Request request = hub.grants.authorize(session, appUid, shellPid,
                birth, generation, actualUid, actualPid);
            hub.sweep();
            if (hub.grants.pending() + hub.focus.size(SystemClock.elapsedRealtime()) >= 8) return null;
            while (!hub.waiting.isEmpty()) {
                Pending pending = hub.waiting.removeFirst();
                String token = grantToken(); ParcelFileDescriptor parcel = null;
                try {
                    pending.check(); hub.grants.issue(request, token, SystemClock.elapsedRealtime());
                    write(pending.socket.getFileDescriptor(), request.packet()); pending.check();
                    parcel = ParcelFileDescriptor.dup(pending.socket.getFileDescriptor());
                    hub.issued.put(token, new Transferred(pending, parcel));
                    Bundle result = new Bundle(); result.putParcelable("fd", parcel);
                    result.putString("grant_token", token); return result;
                } catch (IOException | ErrnoException | IllegalArgumentException unavailable) {
                    hub.grants.cancel(token); close(parcel); pending.close();
                }
            }
            return null;
        }
    }
    static Bundle ack(String session, int appUid, int shellPid, long birth, long generation,
                      String token, int actualUid, int actualPid) {
        caller(shellPid, actualUid, actualPid);
        synchronized (LOCK) {
            Hub hub = active; boolean accepted = false;
            if (hub != null && hub.grants.session.equals(session) && hub.grants.appUid == appUid) {
                AndroidInsideGrant.Request request = hub.grants.authorize(session, appUid, shellPid,
                    birth, generation, actualUid, actualPid);
                hub.sweep(); Transferred transferred = hub.issued.get(token);
                if (transferred != null) try {
                    transferred.pending.check();
                    accepted = hub.focus.acknowledge(request, token, SystemClock.elapsedRealtime());
                    if (accepted) close(hub.issued.remove(token));
                } catch (IOException retired) {
                    hub.grants.cancel(token); close(hub.issued.remove(token));
                }
            }
            Bundle result = new Bundle(); result.putBoolean("acknowledged", accepted); return result;
        }
    }
    static Bundle focus(String session, int appUid, int shellPid, long birth, long generation,
                        String token, IBinder windowToken, int windowIdCode, int focusCode, int actualUid, int actualPid) {
        caller(shellPid, actualUid, actualPid); final Hub hub;
        if (windowToken == null || !AndroidInsideWindowRelay.transactionsAllowed(windowIdCode, focusCode))
            return error("MALFORMED");
        synchronized (LOCK) {
            hub = active;
            if (hub == null || hub.closed || !hub.grants.session.equals(session) || hub.grants.appUid != appUid)
                return error("HOST_UNAVAILABLE");
            if (!hub.focus.allowed(session, appUid, shellPid, birth, generation, token, actualUid, actualPid,
                    SystemClock.elapsedRealtime())) return error("UNAUTHENTICATED");
        }
        // Do not hold Hub LOCK across synchronous WM Binder. Its duration has no local cancellation bound.
        Bundle result = windowFocus(windowToken, windowIdCode, focusCode);
        synchronized (LOCK) {
            if (active != hub || hub.closed) return error("HOST_UNAVAILABLE");
            if (!hub.focus.allowed(session, appUid, shellPid, birth, generation, token, actualUid, actualPid,
                    SystemClock.elapsedRealtime())) return error("UNAUTHENTICATED");
            return result;
        }
    }
    /** Two descriptor-checked synchronous queries only. No observer registration or arbitrary forwarding. */
    private static Bundle windowFocus(IBinder windowToken, int windowIdCode, int focusCode) {
        long identity = Binder.clearCallingIdentity(); String stage = "WINDOW_SESSION_ACCESS";
        try {
            Object ownSession = AndroidInsideWindowRelay.windowSession();
            if (!(ownSession instanceof IInterface)) throw new IllegalStateException("inside-window-session");
            IBinder session = ((IInterface) ownSession).asBinder();
            stage = "WINDOW_SESSION_DESCRIPTOR";
            if (session == null || !"android.view.IWindowSession".equals(session.getInterfaceDescriptor()))
                throw new IllegalStateException("inside-window-session");
            IBinder windowId; Parcel request = Parcel.obtain(), reply = Parcel.obtain();
            try {
                stage = "WINDOW_ID_QUERY";
                request.writeInterfaceToken("android.view.IWindowSession"); request.writeStrongBinder(windowToken);
                if (!session.transact(windowIdCode, request, reply, 0) || reply.dataAvail() < 4)
                    throw new IllegalStateException("inside-window-id");
                reply.readException(); windowId = reply.readStrongBinder();
                if (windowId == null || reply.dataAvail() != 0) throw new IllegalStateException("inside-window-id");
            } finally { request.recycle(); reply.recycle(); }
            stage = "WINDOW_ID_DESCRIPTOR";
            if (!"android.view.IWindowId".equals(windowId.getInterfaceDescriptor()))
                throw new IllegalStateException("inside-window-id");
            request = Parcel.obtain(); reply = Parcel.obtain(); boolean focused;
            try {
                stage = "WINDOW_FOCUS_QUERY"; request.writeInterfaceToken("android.view.IWindowId");
                if (!windowId.transact(focusCode, request, reply, 0) || reply.dataAvail() < 4)
                    throw new IllegalStateException("inside-window-focus");
                reply.readException();
                if (reply.dataAvail() != 4) throw new IllegalStateException("inside-window-focus");
                focused = AndroidInsideWindowRelay.focusReply(reply.readInt(), reply.dataAvail());
            } finally { request.recycle(); reply.recycle(); }
            Bundle result = new Bundle(); result.putBoolean("focused", focused); return result;
        } catch (ReflectiveOperationException | RemoteException | RuntimeException | LinkageError unavailable) {
            return error(stage);
        } finally { Binder.restoreCallingIdentity(identity); }
    }
    static Bundle releaseFocus(String session, int appUid, int shellPid, long birth, long generation,
                               String token, int actualUid, int actualPid) {
        caller(shellPid, actualUid, actualPid); boolean released = false;
        synchronized (LOCK) {
            Hub hub = active;
            if (hub != null && !hub.closed && hub.grants.session.equals(session) && hub.grants.appUid == appUid)
                released = hub.focus.release(session, appUid, shellPid, birth, generation, token, actualUid,
                    actualPid, SystemClock.elapsedRealtime());
        }
        Bundle result = new Bundle(); result.putBoolean("released", released); return result;
    }
    static Bundle error(String code) { Bundle value = new Bundle(); value.putString("error", code); return value; }
    private static void caller(int requestedPid, int actualUid, int actualPid) {
        if (actualUid != 2000 || actualPid <= 0 || requestedPid != actualPid)
            throw new SecurityException("inside-caller");
    }
    private static String grantToken() {
        byte[] bytes = new byte[16]; RANDOM.nextBytes(bytes); StringBuilder value = new StringBuilder(32);
        for (byte item : bytes) value.append(String.format(java.util.Locale.ROOT, "%02x", item & 255));
        return value.toString();
    }
    private static final class Hub {
        final AndroidInsideGrant grants;
        final AndroidInsideWindowRelay focus;
        final LocalServerSocket listener;
        final ArrayDeque<Pending> waiting = new ArrayDeque<>();
        final Map<String, Transferred> issued = new HashMap<>();
        volatile boolean closed, admitting = true;
        Hub(String session) throws IOException {
            grants = new AndroidInsideGrant(session, Process.myUid(), Process.myPid());
            focus = new AndroidInsideWindowRelay(grants);
            listener = new LocalServerSocket("loopy-inside-app-" + session);
        }
        void start() {
            Thread accept = new Thread(this::accept, "loopy-inside-accept"); accept.setDaemon(true); accept.start();
            Thread expire = new Thread(() -> {
                while (!closed) {
                    try { Thread.sleep(250); } catch (InterruptedException interrupted) { return; }
                    synchronized (LOCK) { if (!closed) sweep(); }
                }
            }, "loopy-inside-expire"); expire.setDaemon(true); expire.start();
        }
        void accept() {
            while (!closed) {
                LocalSocket socket;
                try { socket = listener.accept(); }
                catch (IOException unavailable) {
                    synchronized (LOCK) { close(); if (active == this) active = null; }
                    return;
                }
                try {
                    Pending pending = new Pending(socket);
                    synchronized (LOCK) {
                        sweep();
                        if (closed || !admitting || active != this
                            || waiting.size() + issued.size() + focus.size(SystemClock.elapsedRealtime()) >= 8) pending.close();
                        else waiting.addLast(pending);
                    }
                } catch (IOException | IllegalArgumentException unavailable) {
                    AndroidInsideAppHub.close(socket);
                }
            }
        }
        void sweep() {
            long now = SystemClock.elapsedRealtime();
            while (!waiting.isEmpty() && now >= waiting.peekFirst().deadline) waiting.removeFirst().close();
            for (String token : grants.expire(now)) AndroidInsideAppHub.close(issued.remove(token));
            focus.size(now);
        }
        void close() {
            if (closed) return;
            closed = true; AndroidInsideAppHub.close(listener);
            while (!waiting.isEmpty()) waiting.removeFirst().close();
            grants.clear(); focus.clear();
            for (Transferred value : issued.values()) AndroidInsideAppHub.close(value); issued.clear();
        }
    }
    private static final class Pending {
        final LocalSocket socket;
        final int pid;
        final long birth, deadline;
        Pending(LocalSocket socket) throws IOException {
            this.socket = socket; Credentials peer = socket.getPeerCredentials();
            if (peer.getUid() != Process.myUid() || peer.getPid() <= 0) throw new IOException("inside-app-peer");
            pid = peer.getPid(); birth = birth(pid); deadline = SystemClock.elapsedRealtime() + 10000;
        }
        void check() throws IOException {
            Credentials peer = socket.getPeerCredentials();
            if (SystemClock.elapsedRealtime() >= deadline || peer.getUid() != Process.myUid()
                || peer.getPid() != pid || birth(pid) != birth) throw new IOException("inside-app-retired");
        }
        // Closing originals/duplicates never shutdowns the shared socket endpoint.
        void close() { AndroidInsideAppHub.close(socket); }
    }
    private static final class Transferred implements java.io.Closeable {
        final Pending pending; final ParcelFileDescriptor parcel;
        Transferred(Pending pending, ParcelFileDescriptor parcel) { this.pending = pending; this.parcel = parcel; }
        @Override public void close() { AndroidInsideAppHub.close(parcel); pending.close(); }
    }
    private static long birth(int pid) throws IOException {
        String root = "/proc/" + pid + "/";
        identity(read(root + "status", 16384), pid);
        long first = parseBirth(read(root + "stat", 4096), pid);
        identity(read(root + "status", 16384), pid);
        long second = parseBirth(read(root + "stat", 4096), pid);
        if (first != second) throw new IOException("inside-app-replaced"); return first;
    }
    private static String read(String path, int maximum) throws IOException {
        byte[] bytes = new byte[maximum + 1]; int count = 0;
        try (FileInputStream input = new FileInputStream(path)) {
            while (count < bytes.length) {
                int got = input.read(bytes, count, bytes.length - count); if (got < 0) break; count += got;
            }
        }
        if (count == 0 || count > maximum) throw new IOException("inside-app-proc-size");
        return new String(bytes, 0, count, StandardCharsets.US_ASCII);
    }
    private static void identity(String text, int pid) throws IOException {
        int pids = 0, tgids = 0, uids = 0;
        for (String line : text.split("\n")) {
            if (line.startsWith("Uid:")) {
                uids++; String[] values = line.substring(4).trim().split("\\s+");
                if (values.length != 4) throw new IOException("inside-app-uid");
                for (String value : values) if (!value.matches("[0-9]{1,10}")
                    || Long.parseLong(value) != Process.myUid()) throw new IOException("inside-app-uid");
            } else if (line.startsWith("Pid:") || line.startsWith("Tgid:")) {
                boolean isPid = line.startsWith("Pid:"); if (isPid) pids++; else tgids++;
                String value = line.substring(isPid ? 4 : 5).trim();
                if (!value.matches("[1-9][0-9]{0,9}") || Long.parseLong(value) != pid)
                    throw new IOException("inside-app-pid");
            }
        }
        if (pids != 1 || tgids != 1 || uids != 1) throw new IOException("inside-app-identity");
    }
    private static long parseBirth(String text, int pid) throws IOException {
        int begin = text.indexOf(" ("), end = text.lastIndexOf(") ");
        if (begin <= 0 || end <= begin || !text.substring(0, begin).equals(String.valueOf(pid)))
            throw new IOException("inside-app-stat");
        String[] fields = text.substring(end + 2).trim().split(" +");
        if (fields.length < 20 || !fields[0].matches("[RSDTtWIP]") || !fields[19].matches("[1-9][0-9]{0,18}"))
            throw new IOException("inside-app-not-live");
        try { return Long.parseLong(fields[19]); }
        catch (NumberFormatException invalid) { throw new IOException("inside-app-birth"); }
    }
    private static void write(FileDescriptor fd, byte[] packet) throws IOException, ErrnoException {
        int flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0);
        Os.fcntlInt(fd, OsConstants.F_SETFL, flags | OsConstants.O_NONBLOCK);
        long deadline = SystemClock.elapsedRealtime() + 1000; int offset = 0;
        while (offset < packet.length) {
            if (SystemClock.elapsedRealtime() >= deadline) throw new IOException("inside-grant-timeout");
            try {
                int count = Os.write(fd, packet, offset, packet.length - offset);
                if (count <= 0) throw new IOException("inside-grant-write"); offset += count;
            } catch (ErrnoException busy) {
                if (busy.errno != OsConstants.EAGAIN && busy.errno != OsConstants.EINTR) throw busy;
                StructPollfd row = new StructPollfd(); row.fd = fd; row.events = (short) OsConstants.POLLOUT;
                Os.poll(new StructPollfd[] {row}, (int) Math.max(1, Math.min(50, deadline - SystemClock.elapsedRealtime())));
                if ((row.revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0)
                    throw new IOException("inside-grant-disconnected");
            }
        }
        if (SystemClock.elapsedRealtime() >= deadline) throw new IOException("inside-grant-timeout");
    }
    private static void close(java.io.Closeable value) {
        if (value != null) try { value.close(); } catch (IOException ignored) { }
    }
    private static void close(LocalServerSocket value) {
        if (value == null) return;
        // A blocked accept retains a kernel socket reference after close(2). Wake it first.
        FileDescriptor fd = value.getFileDescriptor();
        if (fd != null && fd.valid()) try { Os.shutdown(fd, OsConstants.SHUT_RDWR); }
        catch (ErrnoException ignored) { /* Still close this owned listener; rebind remains fail-closed. */ }
        try { value.close(); } catch (IOException ignored) { }
    }
}
