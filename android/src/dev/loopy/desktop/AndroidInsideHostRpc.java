package dev.loopy.desktop;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/** Fixed typed Binder transport. No generic bundles, caller-selected commands or file paths. */
public final class AndroidInsideHostRpc {
    public static final String DESCRIPTOR = "dev.loopy.desktop.inside.host.v1";
    public static final int START = 1, STATUS = 2, STOP = 3, DIAGNOSTIC = 4, DESTROY = 16777115;
    public static final class Reply {
        public final String state;
        public final int pid;
        public final long birth, generation;
        public final boolean cleanup;
        public Reply(String state, int pid, long birth, long generation, boolean cleanup) {
            if (state == null || !state.matches("STARTING|READY|STOPPING|CLEANUP_PENDING|STOPPED|REFUSED")
                    || generation <= 0 || pid < 0 || birth < 0 || (pid == 0) != (birth == 0)
                    || (state.equals("READY") && pid == 0)
                    || (cleanup && !state.equals("STOPPED") && !state.equals("REFUSED"))
                    || (state.equals("STOPPED") && !cleanup))
                throw new IllegalArgumentException("inside-host-reply");
            this.state = state; this.pid = pid; this.birth = birth;
            this.generation = generation; this.cleanup = cleanup;
        }
        static Reply read(Parcel input) {
            String state = input.readString(); int pid = input.readInt();
            long birth = input.readLong(), generation = input.readLong(); int clean = input.readInt();
            if (clean != 0 && clean != 1) throw new IllegalArgumentException("inside-host-reply");
            Reply result = new Reply(state, pid, birth, generation, clean == 1);
            exact(input); return result;
        }
        void write(Parcel output) {
            output.writeString(state); output.writeInt(pid); output.writeLong(birth);
            output.writeLong(generation); output.writeInt(cleanup ? 1 : 0);
        }
    }
    static void exact(Parcel data) {
        if (data.dataAvail() != 0) throw new IllegalArgumentException("inside-host-extra-data");
    }
    static void writeDiagnostic(Parcel output, AndroidInsideChildDiagnostic.Snapshot value) {
        output.writeInt(value.available ? 1 : 0); output.writeInt(value.pid); output.writeLong(value.birth);
        output.writeLong(value.generation); output.writeInt(value.failure == null ? 0 : 1);
        if (value.failure != null) {
            output.writeString(value.failure.stage); output.writeString(value.failure.reason);
            output.writeLong(value.failure.sequence);
        }
    }
    private static AndroidInsideChildDiagnostic.Snapshot readDiagnostic(Parcel input) {
        if (input.dataAvail() > 1024) throw new IllegalArgumentException("inside-child-diagnostic-size");
        int available = input.readInt(), pid = input.readInt();
        long birth = input.readLong(), generation = input.readLong(); int present = input.readInt();
        if ((available != 0 && available != 1) || (present != 0 && present != 1))
            throw new IllegalArgumentException("inside-child-diagnostic-flags");
        AndroidInsideChildDiagnostic.Record failure = present == 0 ? null
            : new AndroidInsideChildDiagnostic.Record(input.readString(), input.readString(), input.readLong());
        AndroidInsideChildDiagnostic.Snapshot result = new AndroidInsideChildDiagnostic.Snapshot(
            available == 1, pid, birth, generation, failure);
        exact(input); return result;
    }
    public static final class Client {
        private final IBinder remote;
        public Client(IBinder remote) {
            if (remote == null) throw new IllegalArgumentException("inside-host-binder"); this.remote = remote;
        }
        public Reply start(String session, int appUid, int appPid, long appBirth, String sourceDir,
                String buildId, long generation, IBinder owner) throws RemoteException {
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR); data.writeString(session); data.writeInt(appUid);
                data.writeInt(appPid); data.writeLong(appBirth); data.writeString(sourceDir);
                data.writeString(buildId); data.writeLong(generation); data.writeStrongBinder(owner);
                return transact(START, data, reply, generation);
            } finally { reply.recycle(); data.recycle(); }
        }
        public Reply status(long generation) throws RemoteException { return generation(STATUS, generation); }
        public Reply stop(long generation) throws RemoteException { return generation(STOP, generation); }
        public AndroidInsideChildDiagnostic.Snapshot diagnostics(long generation) throws RemoteException {
            if (generation <= 0) throw new IllegalArgumentException("inside-host-generation");
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR); data.writeLong(generation);
                if (!remote.transact(DIAGNOSTIC, data, reply, 0)) throw new RemoteException("inside-host-unavailable");
                reply.readException(); AndroidInsideChildDiagnostic.Snapshot result = readDiagnostic(reply);
                if (result.generation != generation) throw new IllegalArgumentException("inside-host-generation");
                return result;
            } finally { reply.recycle(); data.recycle(); }
        }
        private Reply generation(int code, long generation) throws RemoteException {
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR); data.writeLong(generation);
                return transact(code, data, reply, generation);
            } finally { reply.recycle(); data.recycle(); }
        }
        private Reply transact(int code, Parcel data, Parcel reply, long generation) throws RemoteException {
            if (generation <= 0) throw new IllegalArgumentException("inside-host-generation");
            if (!remote.transact(code, data, reply, 0)) throw new RemoteException("inside-host-unavailable");
            reply.readException(); Reply value = Reply.read(reply);
            if (value.generation != generation) throw new IllegalArgumentException("inside-host-generation");
            return value;
        }
    }
    private AndroidInsideHostRpc() { }
}
