package org.omaroid.surface;

import android.view.Surface;

final class Host implements AutoCloseable {
    private long ptr;
    private final Thread worker;
    volatile boolean success;

    Host(int instance, int uid, int width, int height, int refresh, Runnable ended) {
        ptr = create(instance);
        if (ptr == 0) throw new IllegalStateException("Surface endpoint unavailable");
        worker = new Thread(() -> {
            success = run(ptr, uid, width, height, refresh);
            synchronized (this) {
                destroy(ptr);
                ptr = 0;
            }
            ended.run();
        }, "Android-output");
        worker.start();
    }

    synchronized void attach(Surface surface) {
        if (ptr != 0) surface(ptr, surface);
    }

    synchronized boolean send(int kind, int a, int b) {
        return ptr != 0 && input(ptr, kind, a, b);
    }

    synchronized boolean text(char action, CharSequence value) {
        if (ptr == 0 || value.length() > 2048) return false;
        return compose(ptr, action, value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    synchronized String statistics() {
        if (ptr==0) return "출력 종료";
        long frames=counts(ptr,false), fences=counts(ptr,true);
        return "부분 그리기 / 전체 그리기 횟수: "+(frames>>>32)+" / "+(frames & 0xffffffffL)
                +"\nGPU 대기 / 기타 동기화: "+(fences>>>32)+" / "+(fences & 0xffffffffL);
    }

    boolean alive() { return worker.isAlive(); }
    void join() throws InterruptedException { worker.join(5000); }
    public synchronized void close() { if (ptr != 0) stop(ptr); }

    private static native long counts(long ptr, boolean fences);
    private static native long create(int instance);
    private static native boolean run(long ptr, int uid, int width, int height, int refresh);
    private static native void surface(long ptr, Surface surface);
    private static native boolean input(long ptr, int kind, int a, int b);
    private static native boolean compose(long ptr, int action, byte[] value);
    private static native void stop(long ptr);
    private static native void destroy(long ptr);
}
