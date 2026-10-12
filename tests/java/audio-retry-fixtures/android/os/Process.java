package android.os;
public class Process {
    public static final int THREAD_PRIORITY_AUDIO = -16;
    public static int myUid() { return android.system.Os.ownedUid(); }
    public static int myPid() { return Math.toIntExact(java.lang.ProcessHandle.current().pid()); }
    public static void setThreadPriority(int ignored) { }
}
