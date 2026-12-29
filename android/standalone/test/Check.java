package org.omaroid.surface;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import java.util.Arrays;
import java.util.concurrent.*;

public final class Check extends Instrumentation {
    private String task;
    private final Bundle result=new Bundle();

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        task=args.getString("task","probe");
        start();
    }

    @Override public void onStart() {
        try {
            if (!Arrays.asList("probe","game","audio","build","session","ime","activity","web","reconnect","install","upgrade","motion","input","provision","tools","refresh","fresh","reject","shape","visual","repair","rollback","corrupt","fallback","github","restore").contains(task)) throw new IllegalArgumentException(task);
            System.loadLibrary("surface");
            result.putInt("uid",Process.myUid());
            result.putString("package",getTargetContext().getPackageName());
            if (task.equals("shape")) {
                String value=RemoteImages.preferences(getTargetContext()).getString("active","");
                result.putInt("length",value.length());
                result.putInt("lines",value.split("\n",-1).length);
                result.putBoolean("newline",value.endsWith("\n"));
            }
            else if (task.equals("motion") || task.equals("input")) Performance.run(getTargetContext(),task,result);
            else if (task.equals("fresh") || task.equals("reject") || task.equals("repair") || task.equals("rollback") || task.equals("corrupt") || task.equals("restore")) RemoteCheck.run(getTargetContext(),task,result);
            else if (task.equals("provision") || task.equals("tools") || task.equals("refresh") || task.equals("github")) {
                if (!RemoteImages.LITE.equals(getTargetContext().getPackageName())) throw new AssertionError("Not Lite");
                RemoteImages.preferences(getTargetContext()).edit().putString("url",task.equals("github") ? RemoteImages.GITHUB : RemoteImages.LOCAL)
                        .putBoolean("tools",!task.equals("provision")).putBoolean("update",true).commit();
                new LauncherCheck().run(this,result);
                result.putString("version",RemoteImages.active(RemoteImages.preferences(getTargetContext())).split("\n")[2]);
                result.putBoolean("tools",RemoteImages.preferences(getTargetContext()).getBoolean("activeTools",false));
            }
            else if (task.equals("fallback")) {
                android.content.SharedPreferences prefs=RemoteImages.preferences(getTargetContext());
                String original=RemoteImages.active(prefs);
                if (original==null || !RemoteImages.LOCAL.equals(prefs.getString("activeUrl",null))) throw new AssertionError("Not a test fixture");
                prefs.edit().putString("url",RemoteImages.LOCAL).putBoolean("update",true).commit();
                try { new LauncherCheck().run(this,result); throw new AssertionError("Failed update accepted"); }
                catch (AssertionError expected) { if (!"Launch: failed".equals(expected.getMessage())) throw expected; }
                if (!original.equals(RemoteImages.active(prefs)) || prefs.getBoolean("update",true)) throw new AssertionError("Lost active version");
                result.putString("retained",original.split("\n")[2]);
            }
            else if (task.equals("install")) InstallCheck.run(getTargetContext(),result);
            else if (task.equals("upgrade")) LauncherCheck.upgrade(this,result);
            else if (task.equals("activity")) new LauncherCheck().run(this,result);
            else if (task.equals("web")) LauncherCheck.web(this,result);
            else exercise();
            result.putString("passed",task);
            finish(Activity.RESULT_OK,result);
        } catch (Throwable e) {
            android.util.Log.e("OmaroidCheck","failure",e);
            result.putString("failure",e.toString());
            finish(Activity.RESULT_CANCELED,result);
        }
    }

    private void exercise() throws Exception {
        boolean normal=task.equals("session");
        CountDownLatch ready=new CountDownLatch(1);
        DesktopRuntime runtime = new DesktopRuntime(getTargetContext(),(label,percent)->{
            if (label.equals("ready")) ready.countDown();
            if (percent%10==0) android.util.Log.i("OmaroidCheck",label+" "+percent);
        });
        FutureTask<Integer> run=new FutureTask<>(()->runtime.run(normal ? "" : task));
        Host host=Mode.BALANCED.start(0,Process.myUid(),()->{});
        try (ImageReader reader=ImageReader.newInstance(1920,1280,PixelFormat.RGBA_8888,4)) {
            host.attach(reader.getSurface());
            new Thread(run,"StandaloneCheck").start();
            int frames=0, stage=0;
            long deadline=SystemClock.elapsedRealtime()+300000;
            while (!run.isDone() && SystemClock.elapsedRealtime()<deadline) {
                try (Image image=reader.acquireNextImage()) {
                    if (image==null) { Thread.sleep(5); continue; }
                    frames++;
                    if (normal && ready.getCount()==0 && stage==0) {
                        stage=1;
                        runtime.stop();
                    }
                    int color=Probe.pixel(image,1);
                    if (task.equals("visual") && stage==0 && Probe.near(color,0x00aa77)) {
                        Image.Plane plane=image.getPlanes()[0];
                        android.graphics.Bitmap bmp=android.graphics.Bitmap.createBitmap(plane.getRowStride()/4,image.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
                        java.nio.ByteBuffer pixels=plane.getBuffer();
                        pixels.rewind();
                        bmp.copyPixelsFromBuffer(pixels);
                        java.io.ByteArrayOutputStream png=new java.io.ByteArrayOutputStream();
                        android.graphics.Bitmap.createScaledBitmap(bmp,960,640,true).compress(android.graphics.Bitmap.CompressFormat.JPEG,80,png);
                        result.putString("testFrame",android.util.Base64.encodeToString(png.toByteArray(),android.util.Base64.NO_WRAP));
                        stage=1;
                    }
                    if (task.equals("ime") && stage==0 && Probe.near(color,0x00aa77)) {
                        Thread.sleep(180);
                        if (!host.text('P',"하") || !host.text('C',"한글")) throw new AssertionError("IME input");
                        stage=1;
                    }
                    if (task.equals("probe") || task.equals("reconnect")) {
                        boolean split=Probe.near(Probe.pixel(image,2),0x3344cc);
                        if (split && Probe.near(color,0x00aa77)) {
                            if (task.equals("reconnect") && stage==0) {
                                host.close(); host.join();
                                if (host.alive()) throw new AssertionError("Output still active");
                                try (Image stale=reader.acquireLatestImage()) {}
                                host=Mode.BALANCED.start(0,Process.myUid(),()->{});
                                host.attach(reader.getSurface());
                                stage=-1;
                            } else stage=1;
                        }
                        if (stage==1 && split && Probe.near(color,0xed7733)) stage=2;
                    }
                }
            }
            result.putInt("frames",frames);
            result.putInt("stage",stage);
            int code=run.get(2,TimeUnit.SECONDS);
            result.putInt("exit",code);
            if (code!=0 || frames<1 || (task.equals("probe") || task.equals("reconnect")) && stage!=2 || (normal || task.equals("ime")) && stage!=1) throw new AssertionError("guest or pixel check");
        } finally {
            runtime.stop();
            host.close();
            host.join();
            if (!run.isDone()) run.get(15,TimeUnit.SECONDS);
        }
    }
}
