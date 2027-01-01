package org.omaroid.surface;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import java.nio.ByteBuffer;

public final class BrowserProbe {
    static int identify(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer data = plane.getBuffer();
        int frame = 0, place = 1;
        for (int i = 0; i < 4; i++) {
            int offset = plane.getRowStride() * (image.getHeight() / 2) + plane.getPixelStride() * (image.getWidth() * (2*i+1) / 8);
            int primary = -1;
            for (int c = 0; c < 3; c++) {
                int value = data.get(offset + c) & 255;
                if (value > 200 && primary < 0) primary = c;
                else if (value > 55) return -1;
            }
            if (primary < 0) return -1;
            frame += ((primary + 6 - i) % 3) * place;
            place *= 3;
        }
        return frame;
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        try (ImageReader reader = ImageReader.newInstance(1920, 1280, PixelFormat.RGBA_8888, 4);
             Host host = new Host(Integer.parseInt(args[1]), android.os.Process.myUid(), 1920, 1280, 120000, () -> {})) {
            host.attach(reader.getSurface());
            System.out.println("LISTENING");
            boolean player = args.length == 3 && args[2].equals("player");
            int expected = player ? 60 : 50;
            int first = -1, last = -1, count = 0;
            long start = 0, finish = 0;
            long deadline = SystemClock.elapsedRealtime() + 45000;
            while (host.alive() && SystemClock.elapsedRealtime() < deadline) {
                try (Image image = reader.acquireNextImage()) {
                    if (image == null) { Thread.sleep(4); continue; }
                    int frame = identify(image);
                    if (frame < 0 || frame >= expected || frame == last) continue;
                    if (frame < last) throw new AssertionError("out of order");
                    finish = System.nanoTime();
                    if (first < 0) { first = frame; start = finish; }
                    last = frame;
                    count++;
                }
            }
            System.out.printf("BROWSER SURFACE first=%d last=%d distinct=%d%n", first, last, count);
            if (player) System.out.printf("PLAYER SURFACE elapsed_ns=%d%n", finish-start);
            if (!host.success || first != 0 || last != expected-1 || count != expected)
                throw new AssertionError("browser pixels");
        }
    }
}
