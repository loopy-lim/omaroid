package org.omaroid.surface;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import java.io.File;
import java.io.PrintWriter;
import java.nio.ByteBuffer;

public final class WorkProbe {
    static int marker(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer bytes = plane.getBuffer();
        int pos = image.getHeight()/2 * plane.getRowStride() + (image.getWidth()*44/100) * plane.getPixelStride();
        int r = (bytes.get(pos)&255)-16, g = (bytes.get(pos+1)&255)-16;
        int x = Math.round(r/18f), y = Math.round(g/20f);
        if (Math.abs((bytes.get(pos+2)&255)-96)>4 || Math.abs(x*18-r)>4 || Math.abs(y*20-g)>4 || x<0 || x>11 || y<0 || y>7) return -1;
        return x + 12*y;
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        File rt = new File(args[2], "rt");
        File go = new File(rt, "go"), finished = new File(rt, "finished");
        long[] sent = new long[91], observed = new long[91];
        long first = 0;
        int seen = -1, submit = 0;
        try (ImageReader reader = ImageReader.newInstance(1920,1280,PixelFormat.RGBA_8888,4);
             Host host = new Host(Integer.parseInt(args[1]), android.os.Process.myUid(),1920,1280,120000,()->{})) {
            host.attach(reader.getSurface());
            System.out.println("LISTENING");
            long end = SystemClock.elapsedRealtime() + 48000;
            while (host.alive() && SystemClock.elapsedRealtime()<end) {
                try (Image image = reader.acquireNextImage()) {
                    if (image != null) {
                        int id = marker(image);
                        if (id == 95 && first == 0) first = System.nanoTime();
                        if (id >= 0 && id<=90 && id!=seen) {
                            if (id!=submit || id!=seen+1) throw new AssertionError("unexpected ID " + id);
                            observed[id] = System.nanoTime();
                            seen = id;
                            if (id==90) finished.createNewFile();
                        }
                    } else Thread.sleep(1);
                }
                if (seen==submit && seen<90 && go.isFile()) {
                    if (seen==0) host.send(1, 32768, 35840);
                    Thread.sleep(35);
                    sent[++submit]=System.nanoTime();
                    boolean ok;
                    if (submit<=30) ok=host.send(3,30,1) && host.send(3,30,0);
                    else if (submit<=60) ok=host.send(2,272,1) && host.send(2,272,0);
                    else ok=host.send(4,0,120);
                    if (!ok) throw new AssertionError("input rejected");
                }
            }
            System.out.printf("OBSERVED first=%d id=%d sent=%d host=%b%n", first, seen, submit, host.success);
            if (seen!=90 || !host.success || first==0) throw new AssertionError("missing browser evidence");
            try (PrintWriter output = new PrintWriter(new File(rt,"timing"))) {
                output.println(first);
                for (int i=1; i<=90; i++) output.println(sent[i]+" "+observed[i]);
            }
        }
    }
}
