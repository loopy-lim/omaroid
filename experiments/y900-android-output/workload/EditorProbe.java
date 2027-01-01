package org.omaroid.surface;

import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;

public final class EditorProbe {
    static void key(Host host, int key, int state) {
        if (!host.send(3,key,state)) throw new AssertionError("key rejected");
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        File rt = new File(args[2], "rt"), ready = new File(rt,"edit-ready"), done = new File(rt,"edit-done");
        File doc = new File(rt,"surface-edit.txt");
        long save = 0, seen = 0;
        int frames = 0;
        try (ImageReader reader = ImageReader.newInstance(1920,1280,PixelFormat.RGBA_8888,4);
             Host host = new Host(Integer.parseInt(args[1]), android.os.Process.myUid(),1920,1280,120000,()->{})) {
            host.attach(reader.getSurface());
            System.out.println("LISTENING");
            long end = SystemClock.elapsedRealtime()+40000;
            while (host.alive() && SystemClock.elapsedRealtime()<end) {
                try (Image image=reader.acquireLatestImage()) {
                    if (image != null) frames++;
                    else Thread.sleep(2);
                }
                if (save==0 && ready.isFile()) {
                    for (int code : new int[]{24,50,30,19,24,23,32}) {
                        key(host,code,1);key(host,code,0);
                        Thread.sleep(35);
                    }
                    key(host,29,1);
                    save=System.nanoTime();
                    key(host,31,1);key(host,31,0);key(host,29,0);
                }
                if (save!=0 && seen==0 && doc.length()==7 && "omaroid".equals(new String(Files.readAllBytes(doc.toPath()),StandardCharsets.UTF_8))) {
                    seen=System.nanoTime();
                    done.createNewFile();
                }
            }
            if (!host.success || save==0 || seen<=save || frames==0) throw new AssertionError("save not observed");
            System.out.printf("EDITOR save=%d seen=%d frames=%d%n",save,seen,frames);
        }
    }
}
