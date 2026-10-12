package android.system;

public final class StructStat {
    public final long st_dev, st_ino, st_size;
    public final int st_mode, st_uid;
    public final StructTimespec st_mtim, st_ctim;
    public StructStat(long device, long inode, int mode, long size, long nanos) {
        this(device, inode, mode, size, nanos, Os.getuid());
    }
    public StructStat(long device, long inode, int mode, long size, long nanos, int uid) {
        st_dev = device; st_ino = inode; st_mode = mode; st_size = size;
        st_uid = uid;
        st_mtim = new StructTimespec(nanos / 1000000000L, nanos % 1000000000L);
        st_ctim = st_mtim;
    }
}
