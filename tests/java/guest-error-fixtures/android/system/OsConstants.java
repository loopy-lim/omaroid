package android.system;

public final class OsConstants {
    public static final int O_RDONLY = 0, O_NONBLOCK = 1, O_NOFOLLOW = 2, O_CLOEXEC = 4;
    public static boolean S_ISREG(int mode) { return (mode & 0170000) == 0100000; }
    public static boolean S_ISDIR(int mode) { return (mode & 0170000) == 0040000; }
}
