package org.omaroid.surface;

import android.content.Context;
import android.graphics.PixelFormat;
import android.media.ImageReader;
import android.os.*;
import java.io.*;
import java.util.concurrent.*;

final class Performance {
    static void run(Context context, String task, Bundle result) throws Exception {
        Motion sink=new Motion();
        sink.interactive=task.equals("input");
        DesktopRuntime runtime=new DesktopRuntime(context,(s,n)->{});
        FutureTask<Integer> job=new FutureTask<>(()->runtime.run(task));
        HandlerThread thread=new HandlerThread("pixel-check");
        thread.start();
        try (ImageReader reader=ImageReader.newInstance(1920,1280,PixelFormat.RGBA_8888,4);
             Host host=Mode.BALANCED.start(0,android.os.Process.myUid(),()->{})) {
            reader.setOnImageAvailableListener(r->sink.sample(r,host),new Handler(thread.getLooper()));
            host.attach(reader.getSurface());
            new Thread(job,"MotionSession").start();
            int exit=job.get(70,TimeUnit.SECONDS);
            host.join();
            reader.setOnImageAvailableListener(null,null);
            thread.quitSafely();
            thread.join(5000);
            if (exit!=0 || thread.isAlive() || host.alive() || !host.success) throw new AssertionError("Motion shutdown");
            StringWriter records=new StringWriter();
            sink.write(new PrintWriter(records));
            result.putString("sent",runtime.measurement.trim().replace('\n','|'));
            result.putString("received",records.toString().trim().replace('\n','|'));
            result.putLong("appCpuMs",sink.appCpuMs);
            result.putInt("exit",exit);
        } finally {
            runtime.stop();
            thread.quitSafely();
            if (!job.isDone()) job.get(15,TimeUnit.SECONDS);
        }
    }
}
