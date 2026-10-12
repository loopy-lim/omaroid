package dev.loopy.desktop;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

/** Shizuku-created UID2000 Binder. Owns only its fixed supervised broker child. */
public final class AndroidInsideUserService extends Binder {
    private static final String PACKAGE = "dev.loopy.desktop";
    private final Context context;
    private final Object lock = new Object();
    private final int loadedAppUid;
    private final String loadedSource;
    private Scope scope;
    private long lastGeneration;
    private boolean destroying;

    public AndroidInsideUserService(Context context) {
        if (context == null || Process.myUid() != 2000)
            throw new SecurityException("inside-host-shell-required");
        this.context = context;
        ApplicationInfo loaded = context.getApplicationInfo();
        if (loaded == null || loaded.uid < 10000 || loaded.uid >= 100000 || loaded.sourceDir == null
                || !PACKAGE.equals(loaded.packageName)) throw new SecurityException("inside-host-context");
        loadedAppUid = loaded.uid; loadedSource = loaded.sourceDir;
        // No child, thread, activity initialization or provider access occurs in the constructor.
    }
    private static final class Caller {
        final int uid, pid; final long birth; final String source;
        Caller(int uid, int pid, long birth, String source) {
            this.uid = uid; this.pid = pid; this.birth = birth; this.source = source;
        }
    }
    private final class Scope implements IBinder.DeathRecipient {
        final String session, source, build;
        final int appUid, appPid; final long appBirth, generation;
        final IBinder owner;
        final AndroidInsideOwnedChild child;
        boolean ownerDead, linked;
        Scope(String session, Caller caller, String build, long generation, IBinder owner) {
            this.session = session; source = caller.source; this.build = build;
            appUid = caller.uid; appPid = caller.pid; appBirth = caller.birth;
            this.generation = generation; this.owner = owner;
            child = new AndroidInsideOwnedChild(session, appUid, source, generation,
                () -> beforeLaunch(this), AndroidInsideUserService.this::completion);
        }
        boolean same(String session, Caller caller, String source, String build, long generation, IBinder owner) {
            return this.generation == generation && this.session.equals(session) && this.owner.equals(owner)
                && appUid == caller.uid && appPid == caller.pid && appBirth == caller.birth
                && this.source.equals(source) && this.build.equals(build);
        }
        boolean caller(Caller caller) {
            return appUid == caller.uid && appPid == caller.pid && appBirth == caller.birth;
        }
        @Override public void binderDied() {
            synchronized (lock) { ownerDead = true; child.requestStop(); }
        }
        void unlink() { if (linked) { owner.unlinkToDeath(this, 0); linked = false; } }
    }
    /** Actual Binder credentials and proc birth are read before clearing Binder identity. */
    private Caller caller() throws Exception {
        int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
        ApplicationInfo current = context.getPackageManager().getApplicationInfo(PACKAGE, 0);
        if (Process.myUid() != 2000 || current == null || !current.enabled || current.uid != loadedAppUid
                || uid != current.uid || pid <= 0 || current.sourceDir == null
                || !loadedSource.equals(current.sourceDir)) throw new SecurityException("inside-host-caller");
        return new Caller(uid, pid, AndroidInsideShell.birth(pid, uid), current.sourceDir);
    }
    private void beforeLaunch(Scope expected) throws Exception {
        synchronized (lock) {
            if (scope != expected || expected.ownerDead || destroying || !expected.owner.isBinderAlive())
                throw new SecurityException("inside-host-owner");
        }
        ApplicationInfo current = context.getPackageManager().getApplicationInfo(PACKAGE, 0);
        if (!current.enabled || current.uid != expected.appUid || !expected.source.equals(current.sourceDir)
                || !AndroidInsideBuild.ID.equals(expected.build)
                || AndroidInsideShell.birth(expected.appPid, expected.appUid) != expected.appBirth)
            throw new SecurityException("inside-host-version");
        synchronized (lock) {
            if (scope != expected || expected.ownerDead || destroying || !expected.owner.isBinderAlive())
                throw new SecurityException("inside-host-owner");
        }
    }
    private static AndroidInsideHostRpc.Reply refused(long generation, boolean cleanup) {
        return new AndroidInsideHostRpc.Reply("REFUSED", 0, 0, generation, cleanup);
    }
    private AndroidInsideHostRpc.Reply start(String session, Caller caller, String source, String build,
            long generation, IBinder owner) throws RemoteException {
        if (session == null || !session.matches("[A-Za-z0-9-]{1,64}") || source == null
                || source.length() > 1024 || !caller.source.equals(source) || build == null
                || !build.matches("[0-9a-f]{64}") || !AndroidInsideBuild.ID.equals(build)
                || generation <= 0 || owner == null) throw new IllegalArgumentException("inside-host-start");
        synchronized (lock) {
            if (scope != null && scope.same(session, caller, source, build, generation, owner))
                return scope.child.snapshot();
            if (destroying || (scope != null && !scope.child.cleanup())) return refused(generation, false);
            if (generation <= lastGeneration) return refused(generation, true);
            if (!owner.isBinderAlive()) return refused(generation, true);
            if (scope != null) scope.unlink();
            Scope next = new Scope(session, caller, build, generation, owner);
            scope = next; lastGeneration = generation;
            try { owner.linkToDeath(next, 0); next.linked = true; }
            catch (RemoteException dead) { next.ownerDead = true; next.child.requestStop(); }
            next.child.start(); return next.child.snapshot();
        }
    }
    private AndroidInsideHostRpc.Reply status(Caller caller, long generation, boolean stop) {
        if (generation <= 0) throw new IllegalArgumentException("inside-host-generation");
        synchronized (lock) {
            if (scope == null) return refused(generation, true);
            if (scope.generation != generation || !scope.caller(caller))
                return refused(generation, scope.child.cleanup());
            if (stop) scope.child.requestStop();
            return scope.child.snapshot();
        }
    }
    private void destroy() {
        synchronized (lock) { destroying = true; if (scope != null) scope.child.requestStop(); }
        completion();
    }
    private AndroidInsideChildDiagnostic.Snapshot diagnostics(Caller caller, long generation) {
        if (generation <= 0) throw new IllegalArgumentException("inside-host-generation");
        synchronized (lock) {
            if (scope == null || scope.generation != generation || !scope.caller(caller))
                return AndroidInsideChildDiagnostic.unavailable(generation);
            return scope.child.diagnostics();
        }
    }
    private void completion() {
        synchronized (lock) {
            if (!destroying || (scope != null && !scope.child.cleanup())) return;
            if (scope != null) scope.unlink();
            // Called only without a child or after its exact clean ACK and retained-Process reaping.
            System.exit(0);
        }
    }
    @Override public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == IBinder.INTERFACE_TRANSACTION) { if (reply != null) reply.writeString(AndroidInsideHostRpc.DESCRIPTOR); return true; }
        if (code != AndroidInsideHostRpc.START && code != AndroidInsideHostRpc.STATUS
                && code != AndroidInsideHostRpc.STOP && code != AndroidInsideHostRpc.DIAGNOSTIC
                && code != AndroidInsideHostRpc.DESTROY) return false;
        try {
            data.enforceInterface(AndroidInsideHostRpc.DESCRIPTOR);
            if (data.dataSize() > 4096) throw new IllegalArgumentException("inside-host-extra-data");
            if (code == AndroidInsideHostRpc.DESTROY) {
                AndroidInsideHostRpc.exact(data);
                if (Binder.getCallingUid() != 2000 || Process.myUid() != 2000)
                    throw new SecurityException("inside-host-destroy-caller");
                long identity = Binder.clearCallingIdentity();
                try { destroy(); } finally { Binder.restoreCallingIdentity(identity); }
                if (reply != null) reply.writeNoException(); return true;
            }
            if (reply == null || (flags & IBinder.FLAG_ONEWAY) != 0)
                throw new IllegalArgumentException("inside-host-reply-required");
            Caller caller = caller();
            if (code == AndroidInsideHostRpc.DIAGNOSTIC) {
                long generation = data.readLong(); AndroidInsideHostRpc.exact(data);
                long identity = Binder.clearCallingIdentity(); AndroidInsideChildDiagnostic.Snapshot diagnostic;
                try { diagnostic = diagnostics(caller, generation); }
                finally { Binder.restoreCallingIdentity(identity); }
                reply.writeNoException(); AndroidInsideHostRpc.writeDiagnostic(reply, diagnostic); return true;
            }
            AndroidInsideHostRpc.Reply result;
            if (code == AndroidInsideHostRpc.START) {
                String session = data.readString(); int uid = data.readInt(), pid = data.readInt();
                long birth = data.readLong(); String source = data.readString(), build = data.readString();
                long generation = data.readLong(); IBinder owner = data.readStrongBinder(); AndroidInsideHostRpc.exact(data);
                if (uid != caller.uid || pid != caller.pid || birth != caller.birth)
                    throw new SecurityException("inside-host-start-caller");
                long identity = Binder.clearCallingIdentity();
                try { result = start(session, caller, source, build, generation, owner); }
                finally { Binder.restoreCallingIdentity(identity); }
            } else {
                long generation = data.readLong(); AndroidInsideHostRpc.exact(data);
                long identity = Binder.clearCallingIdentity();
                try { result = status(caller, generation, code == AndroidInsideHostRpc.STOP); }
                finally { Binder.restoreCallingIdentity(identity); }
            }
            reply.writeNoException(); result.write(reply); return true;
        } catch (SecurityException denied) {
            if (reply != null) reply.writeException(new SecurityException("inside-host-denied")); return true;
        } catch (Exception unavailable) {
            if (reply != null) reply.writeException(new IllegalArgumentException("inside-host-refused")); return true;
        }
    }
}
