package org.omaroid.surface;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import java.io.File;
import java.nio.ByteBuffer;

public final class LabProbe {
    static int marker(Image image) {
        Image.Plane p = image.getPlanes()[0];
        ByteBuffer b = p.getBuffer();
        int i = image.getWidth()/2 * p.getPixelStride() + image.getHeight()/10 * p.getRowStride();
        return ((b.get(i)&255)<<16) | ((b.get(i+1)&255)<<8) | (b.get(i+2)&255);
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        int id = Integer.parseInt(args[1]), uid = android.os.Process.myUid();
        String task = args[3];
        boolean dual = task.equals("extend") || task.equals("mirror"), game = task.startsWith("game");
        Mode mode = task.equals("switch") ? Mode.QUALITY : task.equals("refresh") ? Mode.GAME : Mode.BALANCED;
        File first = new File(args[2], "rt/first");
        try (ImageReader reader = ImageReader.newInstance(mode.width, mode.height, PixelFormat.RGBA_8888, 4);
             ImageReader second = dual ? ImageReader.newInstance(1280, 800, PixelFormat.RGBA_8888, 4) : null;
             Host host = mode.start(id, uid, () -> {});
             Host external = dual ? new Host(id+1, uid, 1280, 800, 60000, () -> {}) : null) {
            host.attach(reader.getSurface());
            if (dual) external.attach(second.getSurface());
            System.out.println("LISTENING");
            long deadline = SystemClock.elapsedRealtime() + 40000;
            boolean primary = false, aux = false, unplugged = false, orange = false, shortcutSent = false;
            int samples = 0, changes = 0, previous = 0;
            while (host.alive() && SystemClock.elapsedRealtime() < deadline) {
                try (Image image = reader.acquireNextImage(); Image other = dual && !unplugged ? second.acquireNextImage() : null) {
                    if (image != null) {
                        int rgb = Probe.pixel(image, 1);
                        if (game) {
                            int color = marker(image);
                            int n = Probe.near(color, 0x18e4bc) ? 1 : Probe.near(color, 0xff6048) ? 2 : 0;
                            if (n != 0) {
                                if (previous != n) changes++;
                                previous = n;
                                samples++;
                            }
                        }
                        if (dual && !unplugged) primary = Probe.near(rgb, 0x00aa77);
                        if (!primary && Probe.near(rgb, 0x00aa77)) {
                            primary = true;
                            if (task.equals("ime")) {
                                Thread.sleep(180);
                                if (!host.text('P', "하") || !host.text('C', "한글")) throw new AssertionError("IME transport");
                            }
                        }
                        if (primary && Probe.near(rgb, 0xed7733)) orange = true;
                    }
                    if (other != null && Probe.near(Probe.pixel(other, 1), 0x00aa77)) aux = true;
                    if (image == null && other == null) Thread.sleep(2);
                }
                if (!shortcutSent && task.equals("shortcut") && first.exists()) {
                    if (!host.send(3,125,1) || !host.send(3,48,1) || !host.send(3,48,0) || !host.send(3,125,0))
                        throw new AssertionError("Super+B transport");
                    shortcutSent = true;
                }
                if (first.exists() && task.equals("before-switch")) {
                    if (!primary || orange) throw new AssertionError("before switch");
                    System.out.println("SIMULATED HOST LOSS while green");
                    System.out.flush();
                    Runtime.getRuntime().halt(0);
                }
                if (first.exists() && dual && !unplugged) {
                    System.out.printf("LAYOUT %s primary=%b secondary=%b%n", task, primary, aux);
                    if (!aux || task.equals("mirror") != primary) throw new AssertionError("layout mismatch " + primary + "/" + aux);
                    external.close();
                    external.join();
                    unplugged = true;
                    primary = orange = false;
                }
            }
            System.out.printf("LAB %s primary=%b orange=%b aux=%b frames=%d transitions=%d%n", task, primary, orange, aux, samples, changes);
            if (!host.success || (dual && (!unplugged || !external.success)) ||
                (game ? changes < 3 : !primary || (!task.equals("ime") && !orange))) throw new AssertionError("Surface evidence");
            System.out.println("PASS LAB " + task);
        }
    }
}
