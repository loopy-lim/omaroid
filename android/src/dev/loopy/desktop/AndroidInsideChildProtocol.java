package dev.loopy.desktop;

import java.nio.charset.StandardCharsets;

/** Bounded fixed child output and conservative ownership state; no Android or process operations. */
public final class AndroidInsideChildProtocol {
    public enum Kind { READY, STOPPED }
    public enum State { STARTING, READY, STOPPING, CLEANUP_PENDING, STOPPED }
    public static final class Line {
        public final Kind kind; public final int pid;
        public final long birth, generation; public final boolean cleanup;
        Line(Kind kind, int pid, long birth, long generation, boolean cleanup) {
            this.kind = kind; this.pid = pid; this.birth = birth; this.generation = generation; this.cleanup = cleanup;
        }
    }
    public static final class Refused extends IllegalArgumentException {
        Refused() { super("inside-child-protocol"); }
    }
    public static Line parse(byte[] completeLine) {
        if (completeLine == null || completeLine.length == 0 || completeLine.length > 192
                || completeLine[completeLine.length - 1] != '\n') throw new Refused();
        for (int index = 0; index < completeLine.length - 1; index++) {
            int value = completeLine[index] & 255;
            if (value != '\t' && (value < 32 || value > 126)) throw new Refused();
        }
        String[] fields = new String(completeLine, 0, completeLine.length - 1,
            StandardCharsets.US_ASCII).split("\t", -1);
        if (fields.length == 4 && fields[0].equals("READY")) {
            long pid = positive(fields[1]);
            if (pid > Integer.MAX_VALUE) throw new Refused();
            return new Line(Kind.READY, (int) pid, positive(fields[2]), positive(fields[3]), false);
        }
        if (fields.length == 3 && fields[0].equals("STOPPED")
                && (fields[1].equals("true") || fields[1].equals("false")))
            return new Line(Kind.STOPPED, 0, 0, positive(fields[2]), fields[1].equals("true"));
        throw new Refused();
    }
    private static long positive(String value) {
        if (!value.matches("[1-9][0-9]{0,18}")) throw new Refused();
        try { return Long.parseLong(value); } catch (NumberFormatException invalid) { throw new Refused(); }
    }
    /** Only the platform's two named boot classpaths; never an arbitrary caller classpath. */
    public static String[] bootClasspath(String value) {
        if (value == null || value.isEmpty() || value.length() > 32768) throw new Refused();
        String[] paths = value.split(":", -1);
        if (paths.length > 128) throw new Refused();
        for (String path : paths) if (!path.matches("/system/framework/[A-Za-z0-9_.-]+\\.jar"
                + "|/apex/com\\.android\\.[a-z0-9.-]+/javalib/[A-Za-z0-9_.-]+\\.jar")) throw new Refused();
        return paths;
    }
    /** Trusted platform owners only, on a read-only mount with no group/world write permission. */
    public static boolean trustedBootFile(int uid, int mode, boolean regular, boolean readOnly) {
        return (uid == 0 || uid == 1000) && regular && readOnly && (mode & 0022) == 0;
    }
    public static final class Tracker {
        private final long generation;
        private int pid; private long birth;
        private State state = State.STARTING;
        private boolean readySeen, stoppedSeen, cleanAck, reaped, failed;
        public Tracker(long generation) {
            if (generation <= 0) throw new Refused(); this.generation = generation;
        }
        private void refuse() { failed(); throw new Refused(); }
        public synchronized void spawned(int pid, long birth) {
            if (this.pid != 0 || pid <= 0 || birth <= 0 || failed || state == State.STOPPED) refuse();
            this.pid = pid; this.birth = birth;
        }
        public synchronized void ready(Line line, boolean identityLive) {
            if (failed || readySeen || stoppedSeen || reaped || pid == 0 || line == null
                    || line.kind != Kind.READY || line.pid != pid || line.birth != birth
                    || line.generation != generation || !identityLive) refuse();
            readySeen = true;
            if (state == State.STARTING) state = State.READY;
        }
        public synchronized void stopping() {
            if (state != State.STOPPED && state != State.CLEANUP_PENDING) state = State.STOPPING;
        }
        public synchronized void stopped(Line line) {
            if (failed || stoppedSeen || pid == 0 || line == null || line.kind != Kind.STOPPED
                    || line.generation != generation) refuse();
            stoppedSeen = true; cleanAck = line.cleanup;
            state = cleanAck && reaped ? State.STOPPED : State.CLEANUP_PENDING;
        }
        public synchronized void reaped() {
            reaped = true;
            state = !failed && cleanAck ? State.STOPPED : State.CLEANUP_PENDING;
        }
        public synchronized void failed() { failed = true; cleanAck = false; state = State.CLEANUP_PENDING; }
        public synchronized void pending() { if (!cleanup()) state = State.CLEANUP_PENDING; }
        /** Only used when ProcessBuilder did not create any child, never for a vanished process. */
        public synchronized void empty() {
            if (pid != 0 || readySeen || stoppedSeen || reaped || failed) refuse();
            cleanAck = true; reaped = true; state = State.STOPPED;
        }
        public synchronized State state() { return state; }
        public synchronized boolean cleanup() { return state == State.STOPPED && cleanAck && reaped && !failed; }
        public synchronized boolean mayStartReplacement() { return cleanup(); }
        public synchronized int pid() { return pid; }
        public synchronized long birth() { return birth; }
    }
    private AndroidInsideChildProtocol() { }
}
