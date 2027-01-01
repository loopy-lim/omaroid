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
    private String task,minutes;
    private final Bundle result=new Bundle();

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        task=args.getString("task","probe");
        minutes=args.getString("minutes","30");
        start();
    }

    @Override public void onStart() {
        try {
            if (!Arrays.asList("probe","game","audio","workloads","desk","apps","session","ime","activity","web","reconnect","install","upgrade","motion","input","input-display","provision","refresh","fresh","incremental","reject","shape","visual","repair","rollback","corrupt","fallback","github","restore","keys","files","clipboard","manage","enable","disable","editor","browser","browser-ui","linux-firefox","linux-chromium","reuse-firefox","reuse-chromium","profile-firefox","profile-chromium","offline","media","decode","project","studio","packages","pkgdbg","persist","dual","soak","battery").contains(task)) throw new IllegalArgumentException(task);
            System.loadLibrary("surface");
            result.putInt("uid",Process.myUid());
            result.putString("package",getTargetContext().getPackageName());
            if (task.equals("shape")) {
                String value=RemoteImages.preferences(getTargetContext()).getString("active","");
                result.putInt("length",value.length());
                result.putInt("lines",value.split("\n",-1).length);
                result.putBoolean("newline",value.endsWith("\n"));
            }
            else if (task.equals("motion") || task.equals("input") || task.equals("input-display")) Performance.run(getTargetContext(),task,result);
            else if (task.equals("fresh") || task.equals("incremental") || task.equals("reject") || task.equals("repair") || task.equals("rollback") || task.equals("corrupt") || task.equals("restore")) RemoteCheck.run(getTargetContext(),task,result);
            else if (task.equals("offline")) {
                RemoteCheck.offline(getTargetContext(),result);
                RemoteImages.useBase(RemoteImages.preferences(getTargetContext()));
                new LauncherCheck().run(this,result);
            }
            else if (task.equals("enable") || task.equals("disable")) {
                boolean enable=task.equals("enable");
                android.content.SharedPreferences prefs=RemoteImages.preferences(getTargetContext());
                prefs.edit().putString("url",RemoteImages.LOCAL).putBoolean("editor",enable).putBoolean("update",true).commit();
                new LauncherCheck().run(this,result);
                if (prefs.getBoolean("activeEditor",!enable)!=enable) throw new AssertionError("Editor selection");
                result.putBoolean("editor",enable);
                result.putString("version",RemoteImages.active(prefs).split("\n")[2]);
            }
            else if (task.equals("provision") || task.equals("refresh") || task.equals("github")) {
                if (!RemoteImages.LITE.equals(getTargetContext().getPackageName())) throw new AssertionError("Not Lite");
                RemoteImages.preferences(getTargetContext()).edit().putString("url",task.equals("github") ? RemoteImages.GITHUB : RemoteImages.LOCAL)
                        .putBoolean("update",true).commit();
                new LauncherCheck().run(this,result);
                result.putString("version",RemoteImages.active(RemoteImages.preferences(getTargetContext())).split("\n")[2]);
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
            else if (task.equals("media")) MediaCheck.run(this,result);
            else if (task.equals("decode")) DecodeCheck.run(getContext(),result);
            else if (task.equals("browser") || task.equals("browser-ui")) BrowserCheck.run(this,result,task.equals("browser-ui"));
            else if (task.equals("persist")) { exercise("packages"); exercise("kept"); }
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
        String layout=String.join("\r\n",java.util.Collections.nCopies(8,"linux"))+"\r\n";
        if (Workspaces.parseLayout(layout+"com.t3tools.t3code")==null || Workspaces.parseLayout(layout)!=null
                || Workspaces.parseLayout(layout+"untrusted.app")!=null || Workspaces.parseLayout(layout+"linux\nlinux")!=null)
            throw new AssertionError("workspace allowlist");
        for (Mode mode:Mode.values()) if (Mode.saved(mode.name())!=mode || mode.width%8!=0 || mode.height%8!=0) throw new AssertionError(mode);
        if (Mode.saved("unknown")!=Mode.ECO || Mode.saved(null)!=Mode.ECO) throw new AssertionError("mode fallback");
        byte[] valid=(layout+"com.discord\n").getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayInputStream chunks=new java.io.ByteArrayInputStream(valid) {
            @Override public synchronized int read(byte[] bytes,int off,int len) { return super.read(bytes,off,Math.min(3,len)); }
        };
        if (!"com.discord".equals(Workspaces.readLayout(chunks)[8]) ||
                Workspaces.readLayout(new java.io.ByteArrayInputStream(Arrays.copyOf(valid,1025)))!=null ||
                Workspaces.readLayout(new java.io.ByteArrayInputStream(new byte[0]))!=null)
            throw new AssertionError("layout document size or content");
        result.putBoolean("workspaceLayout",true);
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

    private static boolean quitDialog(Image image) {
        Image.Plane plane=image.getPlanes()[0];
        int offset=image.getHeight()/4*plane.getRowStride()+image.getWidth()/2*plane.getPixelStride();
        java.nio.ByteBuffer pixels=plane.getBuffer();
        for (int channel=0;channel<3;channel++) if ((pixels.get(offset+channel)&255)<230) return false;
        return true;
    }

    private static void press(Host host,int key) throws InterruptedException {
        host.send(3,key,1);
        host.send(3,key,0);
        Thread.sleep(160);
    }

    private void exercise() throws Exception { exercise(task); }

    private void exercise(String guest) throws Exception {
        boolean normal=task.equals("session") || task.equals("clipboard");
        boolean reuse=task.startsWith("reuse-");
        boolean linuxBrowser=reuse || task.equals("linux-firefox") || task.equals("linux-chromium");
        boolean profile=task.startsWith("profile-");
        boolean battery=task.equals("battery");
        SoakCheck soak=task.equals("soak") || battery ? new SoakCheck(getTargetContext(),result,minutes,battery) : null;
        CountDownLatch ready=new CountDownLatch(1);
        DesktopRuntime runtime = new DesktopRuntime(getTargetContext(),(label,percent)->{
            if (label.equals("ready")) ready.countDown();
            if (percent%10==0) android.util.Log.i("OmaroidCheck",label+" "+percent);
        });
        FutureTask<Integer> run=new FutureTask<>(()->runtime.run(normal ? "" : battery ? "soak" : guest));
        Host host=Mode.BALANCED.start(0,Process.myUid(),()->{});
        boolean dual=task.equals("dual");
        try (ImageReader reader=ImageReader.newInstance(1920,1280,PixelFormat.RGBA_8888,4);
             ImageReader second=dual ? ImageReader.newInstance(1280,800,PixelFormat.RGBA_8888,4) : null;
             Host external=dual ? new Host(1,Process.myUid(),1280,800,60000,()->{}) : null) {
            host.attach(reader.getSurface());
            if (dual) external.attach(second.getSurface());
            new Thread(run,"StandaloneCheck").start();
            int frames=0, stage=0;
            boolean confirmQuit=false;
            long deadline=SystemClock.elapsedRealtime()+(profile || task.equals("studio") || task.equals("persist") ? 1500000 : soak==null ? 300000 : soak.timeout());
            while (!run.isDone() && SystemClock.elapsedRealtime()<deadline) {
                if (soak!=null) soak.tick(runtime.testRuntime);
                if (dual && stage==0) {
                    try (Image image=second.acquireNextImage()) {
                        if (image!=null && Probe.near(Probe.pixel(image,1),0x00aa77)) {
                            external.close();
                            external.join();
                            if (external.alive() || !external.success) throw new AssertionError("Secondary output disconnect");
                            result.putBoolean("secondaryFrame",true);
                            stage=1;
                        }
                    }
                }
                if (task.equals("apps") && stage==0 && runtime.testRuntime!=null && new java.io.File(runtime.testRuntime,"apps-ready").isFile()) {
                    host.send(3,125,1);
                    host.send(3,Controls.scan('f'),1);
                    host.send(3,Controls.scan('f'),0);
                    host.send(3,125,0);
                    stage=1;
                }
                if (task.equals("project") && stage==1 && runtime.testRuntime!=null) {
                    Path rt=runtime.testRuntime.toPath();
                    if (Files.isRegularFile(rt.resolve("preview-port"))) {
                        int port=Integer.parseInt(new String(Files.readAllBytes(rt.resolve("preview-port")),StandardCharsets.US_ASCII));
                        BrowserCheck.project(this,port);
                        Files.createFile(rt.resolve("preview-ok"));
                        result.putBoolean("projectPreview",true);
                        stage=2;
                    }
                }
                try (Image image=reader.acquireNextImage()) {
                    if (image!=null) frames++;
                    if (normal && frames>0 && ready.getCount()==0 && stage==0) {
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
                    if ((task.equals("editor") || task.equals("project")) && stage==0 && runtime.testRuntime!=null && new java.io.File(runtime.testRuntime,"editor-ready").isFile()) {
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
                    if (image==null) { Thread.sleep(5); continue; }
                    int color=Probe.pixel(image,1);
                    if (soak!=null) soak.frame(color);
                    if (confirmQuit && quitDialog(image)) {
                        Thread.sleep(600);
                        press(host,Controls.ENTER);
                        confirmQuit=false;
                    }
                    if (profile && stage<2 && Probe.near(color,stage==0 ? 0x00aa77 : 0xed7733)) {
                        Thread.sleep(2000);
                        host.send(3,Controls.CTRL,1);
                        boolean firefox=task.equals("profile-firefox");
                        press(host,Controls.scan(firefox ? 'q' : 'w'));
                        host.send(3,Controls.CTRL,0);
                        confirmQuit=firefox;
                        stage++;
                    }
                    if (linuxBrowser && (stage==0 || reuse && stage==2) && Probe.near(color,0x00aa77)) {
                        host.send(1,36044,39321);
                        Thread.sleep(250);
                        host.send(2,272,1);
                        host.send(2,272,0);
                        Thread.sleep(1600);
                        press(host,Controls.scan('k'));
                        stage++;
                    }
                    if (linuxBrowser && (stage==1 || stage==3) && Probe.near(color,0xed7733)) stage++;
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
                    if (dual && stage==1 && Probe.near(color,0xed7733)) stage=2;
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
            result.putString("output",String.join("\n",runtime.recentOutput()));
            if (runtime.diagnostics!=null) result.putString("dbg",runtime.diagnostics);
            if (soak!=null) soak.verify();
            result.putInt("exit",code);
            if (code!=0 || frames<1 || (dual || linuxBrowser || profile || task.equals("project") || task.equals("probe") || task.equals("reconnect")) && stage!=(reuse ? 4 : 2) || (normal || task.equals("ime") || task.equals("apps") || task.equals("editor")) && stage!=1) throw new AssertionError("guest or pixel check");
        } finally {
            runtime.stop();
            host.close();
            host.join();
            if (!run.isDone()) {
                try { run.get(15,TimeUnit.SECONDS); }
                catch (ExecutionException stopped) { android.util.Log.w("OmaroidCheck","Stopped check",stopped); }
            }
        }
    }
}
