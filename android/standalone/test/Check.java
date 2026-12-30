package org.omaroid.surface;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Process;
import android.content.Context;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import android.os.SystemClock;
import java.util.Arrays;
import java.util.*;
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
            if (!Arrays.asList("probe","game","audio","build","session","ime","activity","web","reconnect","install","upgrade","motion","input","provision","tools","refresh","fresh","incremental","reject","shape","visual","repair","rollback","corrupt","fallback","github","restore","keys","files","clipboard","manage","enable","disable","editor","browser","browser-ui","offline").contains(task)) throw new IllegalArgumentException(task);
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
            else if (task.equals("fresh") || task.equals("incremental") || task.equals("reject") || task.equals("repair") || task.equals("rollback") || task.equals("corrupt") || task.equals("restore")) RemoteCheck.run(getTargetContext(),task,result);
            else if (task.equals("offline")) {
                RemoteCheck.offline(getTargetContext(),result);
                RemoteImages.useBase(RemoteImages.preferences(getTargetContext()));
                new LauncherCheck().run(this,result);
            }
            else if (task.equals("enable") || task.equals("disable")) {
                boolean enable=task.equals("enable");
                android.content.SharedPreferences prefs=RemoteImages.preferences(getTargetContext());
                prefs.edit().putString("url",RemoteImages.LOCAL).putBoolean("tools",enable).putBoolean("editor",enable).putBoolean("update",true).commit();
                new LauncherCheck().run(this,result);
                if (prefs.getBoolean("activeEditor",!enable)!=enable || prefs.getBoolean("activeTools",!enable)!=enable) throw new AssertionError("Development selection");
                result.putBoolean("editor",enable);
                result.putString("version",RemoteImages.active(prefs).split("\n")[2]);
            }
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
            else if (task.equals("keys")) keys(getTargetContext(),result);
            else if (task.equals("files")) HomeCheck.run(getTargetContext(),result);
            else if (task.equals("upgrade")) LauncherCheck.upgrade(this,result);
            else if (task.equals("activity") || task.equals("manage")) new LauncherCheck().run(this,result,task.equals("manage"));
            else if (task.equals("web")) LauncherCheck.web(this,result);
            else if (task.equals("browser") || task.equals("browser-ui")) BrowserCheck.run(this,result,task.equals("browser-ui"));
            else exercise();
            result.putString("passed",task);
            finish(Activity.RESULT_OK,result);
        } catch (Throwable e) {
            android.util.Log.e("OmaroidCheck","failure",e);
            result.putString("failure",e.toString());
            finish(Activity.RESULT_CANCELED,result);
        }
    }

    private static void keys(Context app, Bundle result) throws Exception {
        String plain="1234567890-=[]\\;',./`", symbols="!@#$%^&*()_+{}|:\"<>?~", letters="qwertyuiopasdfghjklzxcvbnm";
        int[] codes=plain.chars().map(c->Controls.scan((char)c)).toArray(), shifted=symbols.chars().map(c->Controls.scan((char)c)).toArray(), alphabet=letters.chars().map(c->Controls.scan((char)c)).toArray();
        if (!Arrays.equals(codes,new int[]{2,3,4,5,6,7,8,9,10,11,12,13,26,27,43,39,40,51,52,53,41}) || !Arrays.equals(shifted,codes)
                || !Arrays.equals(alphabet,new int[]{16,17,18,19,20,21,22,23,24,25,30,31,32,33,34,35,36,37,38,44,45,46,47,48,49,50})
                || plain.chars().anyMatch(c->Controls.shifted((char)c)) || !symbols.chars().allMatch(c->Controls.shifted((char)c))
                || letters.chars().anyMatch(c->Controls.scan(Character.toUpperCase((char)c))!=Controls.scan((char)c) || !Controls.shifted(Character.toUpperCase((char)c)))
                || Controls.scan(' ')>=0 || Controls.scan('한')>=0) throw new AssertionError("scan table");
        Path base=Files.createTempDirectory(app.getCacheDir().toPath(),"seed-");
        try {
            Path root=Files.createDirectories(base.resolve("root")), skel=Files.createDirectories(root.resolve("etc/skel")), home=Files.createDirectories(base.resolve("home"));
            Files.write(skel.resolve(".bashrc"),"alias ls='ls --color=auto'\n".getBytes(StandardCharsets.UTF_8));
            Files.write(home.resolve(".bashrc"),"mine\n".getBytes(StandardCharsets.UTF_8));
            DesktopRuntime.seed(root.toFile(),home.toFile());
            DesktopRuntime.seed(root.toFile(),home.toFile());
            if (!Arrays.equals(Files.readAllBytes(home.resolve(".bashrc")),"mine\n".getBytes(StandardCharsets.UTF_8)) || !Files.isRegularFile(home.resolve("시작하기.txt"))
                    || home.toFile().list().length!=2 || !Files.isRegularFile(skel.resolve(".bashrc"))) throw new AssertionError("seed");
            Path fresh=Files.createDirectory(base.resolve("fresh"));
            DesktopRuntime.seed(root.toFile(),fresh.toFile());
            if (!Arrays.equals(Files.readAllBytes(fresh.resolve(".bashrc")),Files.readAllBytes(skel.resolve(".bashrc"))) || fresh.toFile().list().length!=2)
                throw new AssertionError("seed");
        } finally { ImageStore.remove(base); }
        result.putString("scan","table");
        result.putInt("entries",plain.length()*2+letters.length()*2);
    }

    private void exercise() throws Exception {
        boolean normal=task.equals("session") || task.equals("clipboard");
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
                        if (task.equals("clipboard")) {
                            for (String value : new String[]{"한글 👋\nnext line\n","second ' $HOME ; $(echo test)","가".repeat(21000)}) {
                                runtime.clipboard.write(value);
                                if (!value.equals(runtime.clipboard.read())) throw new AssertionError("Wayland clipboard mismatch");
                            }
                            try { runtime.clipboard.write("가".repeat(22000)); throw new AssertionError("Oversized clipboard"); }
                            catch (java.io.IOException expected) { if (!"Text too long".equals(expected.getMessage())) throw expected; }
                            result.putString("clipboard","Wayland UTF-8 round trip");
                        }
                        stage=1;
                        runtime.stop();
                    }
                    int color=Probe.pixel(image,1);
                    if (task.equals("editor") && stage==0 && runtime.testRuntime!=null && new java.io.File(runtime.testRuntime,"editor-ready").isFile()) {
                        Thread.sleep(1800);
                        for (char c : "omaroid".toCharArray()) {
                            host.send(3,Controls.scan(c),1);
                            host.send(3,Controls.scan(c),0);
                            Thread.sleep(75);
                        }
                        host.send(3,Controls.CTRL,1);
                        host.send(3,Controls.scan('s'),1);
                        host.send(3,Controls.scan('s'),0);
                        host.send(3,Controls.CTRL,0);
                        stage=1;
                    }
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
