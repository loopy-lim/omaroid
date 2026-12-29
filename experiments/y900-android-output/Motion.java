package org.omaroid.surface;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import java.io.File;
import java.io.PrintWriter;
import java.nio.ByteBuffer;

public final class Motion {
    private final long[] arrival = new long[421];
    private int previous = -1, duplicates, invalid;
    private boolean partial, mouse;
    boolean interactive;
    private Controls pad;
    private final long[] keys = new long[421];
    private long startCpu, usedCpu;
    long appCpuMs;

    private int pixel(Image image, int row) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer b = plane.getBuffer();
        int pos = image.getHeight() * row / 3 * plane.getRowStride() + image.getWidth() / 3 * plane.getPixelStride();
        int x = (b.get(pos) & 255) - 16, y = (b.get(pos + 1) & 255) - 16;
        if (Math.abs((b.get(pos + 2) & 255) - 96) > 3 || x < -3 || x > 210 || y < -3 || y > 156) return -1;
        return (x + 4) / 9 + 24 * ((y + 4) / 9);
    }

    void sample(ImageReader reader, Host host) {
        try (Image image = reader.acquireNextImage()) {
            if (image == null) return;
            int frame = pixel(image, 1), lower = pixel(image, 2);
            if (partial) lower = Probe.near(Probe.pixel(image, 2), 0x3344cc) ? frame : -1;
            long now = System.nanoTime();
            if (frame < 0 || frame >= arrival.length || lower != frame || frame < previous) {
                if (previous >= 60 && previous < 420) invalid++;
            } else if (frame == previous) {
                if (frame >= 60 && frame < 420) duplicates++;
            } else {
                if (frame == 60) {
                    startCpu = android.os.Debug.threadCpuTimeNanos();
                    appCpuMs = android.os.Process.getElapsedCpuTime();
                }
                if (frame == 420) {
                    usedCpu = android.os.Debug.threadCpuTimeNanos() - startCpu;
                    appCpuMs = android.os.Process.getElapsedCpuTime() - appCpuMs;
                }
                previous = frame;
                arrival[frame] = now;
                if (interactive && frame < 420) {
                    if (frame == 0) {
                        host.send(1, 16384, 16384);
                        host.send(2, 272, 1);
                        host.send(2, 272, 0);
                    }
                    keys[frame + 1] = System.nanoTime();
                    if (mouse) host.send(6, (frame % 2 == 0 ? 8 : -8) * 256, 0);
                    else if (pad != null) {
                        pad.stick(7, frame % 2 == 0 ? -1 : 1, 0);
                        pad.stick(7, 0, 0);
                    } else {
                        host.send(3, 30, 1);
                        host.send(3, 30, 0);
                    }
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        Motion sink = new Motion();
        sink.partial = args.length > 3 && args[3].equals("partial");
        sink.mouse = args.length > 3 && args[3].equals("mouse");
        sink.interactive = sink.mouse || (args.length > 3 && args[3].equals("input"));
        Mode mode = args.length > 4 ? Mode.valueOf(args[4]) : Mode.BALANCED;
        HandlerThread thread = new HandlerThread("pixel-check");
        thread.start();
        try (ImageReader reader = ImageReader.newInstance(mode.width, mode.height, PixelFormat.RGBA_8888, 4);
             Host host = mode.start(Integer.parseInt(args[1]), android.os.Process.myUid(), () -> {})) {
            if (args.length > 3 && args[3].equals("pad")) {
                sink.pad = new Controls(host::send);
                sink.interactive = true;
            }
            reader.setOnImageAvailableListener(r -> sink.sample(r, host), new Handler(thread.getLooper()));
            host.attach(reader.getSurface());
            System.out.println("LISTENING");
            while (host.alive()) host.join();
            reader.setOnImageAvailableListener(null, null);
            thread.quitSafely();
            thread.join();
            if (!host.success) throw new AssertionError("presenter failed");
        } finally {
            thread.quitSafely();
            thread.join();
        }
        try (PrintWriter out = new PrintWriter(new File(args[2], "sink.log"))) { sink.write(out); }
    }

    void write(PrintWriter out) {
        out.println("SINK " + invalid + " " + duplicates + " " + usedCpu);
        for (int i = 60; i <= 420; i++) out.println("R " + i + " " + arrival[i]);
        if (interactive) for (int i = 60; i <= 420; i++) out.println("K " + i + " " + keys[i]);
    }
}
