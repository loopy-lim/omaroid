package org.omaroid.surface;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import java.nio.ByteBuffer;

public final class Probe {
    static int pixel(Image image, int row) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer bytes = plane.getBuffer();
        int offset = image.getHeight() * row / 3 * plane.getRowStride() + image.getWidth() / 3 * plane.getPixelStride();
        return ((bytes.get(offset) & 255) << 16) | ((bytes.get(offset + 1) & 255) << 8) | (bytes.get(offset + 2) & 255);
    }

    static boolean near(int rgb, int expected) {
        for (int shift = 0; shift < 24; shift += 8)
            if (Math.abs(((rgb >> shift) & 255) - ((expected >> shift) & 255)) > 11) return false;
        return true;
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        int instance = Integer.parseInt(args[1]);
        try (ImageReader initial = ImageReader.newInstance(1920, 1280, PixelFormat.RGBA_8888, 4);
             ImageReader resized = ImageReader.newInstance(960, 640, PixelFormat.RGBA_8888, 4);
             Host host = new Host(instance, android.os.Process.myUid(), 1920, 1280, 120000, () -> {})) {
            ImageReader target = initial;
            host.attach(target.getSurface());
            System.out.println("LISTENING");
            int frames = 0, last = -1, stage = 0;
            boolean soak = args.length == 3 && args[2].matches("[0-9]+");
            int cycles = 0, total = soak ? Integer.parseInt(args[2]) : 1;
            long deadline = SystemClock.elapsedRealtime() + (soak ? 180000L + total * 11000L : 45000L);
            while (host.alive() && SystemClock.elapsedRealtime() < deadline) {
                if (!soak && stage == 3 && args.length == 3 && !args[2].equals("restart") && new java.io.File(args[2]).isFile()) {
                    System.out.println("DISCONNECT after client exit");
                    break;
                }
                try (Image image = target.acquireLatestImage()) {
                    if (image == null) { Thread.sleep(5); continue; }
                    int rgb = pixel(image, 1), bottom = pixel(image, 2);
                    if (rgb != last && frames < 300) System.out.printf("frame=%d rgb=%06x bottom=%06x width=%d%n", frames, rgb, bottom, image.getWidth());
                    if ((near(rgb, 0x00aa77) || near(rgb, 0xed7733)) && !near(bottom, 0x3344cc)) throw new AssertionError("lower half damaged");
                    last = rgb;
                    ++frames;
                    if (stage == 0 && near(rgb, 0x00aa77)) {
                        host.attach(null);
                        Thread.sleep(180);
                        target = resized;
                        host.attach(target.getSurface());
                        stage = 1;
                    } else if (stage == 1 && near(rgb, 0x00aa77)) {
                        stage = 2;
                        System.out.println("RESTORED green");
                        if (args.length == 3 && args[2].equals("restart")) {
                            System.out.println("SIMULATED HOST LOSS while green");
                            System.out.flush();
                            Runtime.getRuntime().halt(0);
                        }
                        host.send(1, 16384, 16384);
                        host.send(3, 66, 1);
                        host.send(5, 0, 0);
                    } else if (stage == 2 && near(rgb, 0xed7733)) {
                        System.out.println("PASS green -> restored green -> orange");
                        ++cycles;
                        if (soak && cycles < total) {
                            host.attach(null);
                            target = initial;
                            host.attach(target.getSurface());
                            stage = 0;
                        } else stage = 3;
                    }
                }
            }
            host.close();
            host.join();
            System.out.printf("frames=%d stage=%d host=%s%n", frames, stage, host.success);
            if (stage != 3 || !host.success || (soak && cycles != total)) throw new AssertionError("Surface verification failed");
        }
    }
}
