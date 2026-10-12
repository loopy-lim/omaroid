package android.system;

public final class StructTimespec {
    public final long tv_sec, tv_nsec;
    public StructTimespec(long sec, long nanos) { tv_sec = sec; tv_nsec = nanos; }
}
