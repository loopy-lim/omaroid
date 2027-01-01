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

public final class CrossCheck extends Instrumentation {
    private int instance;
    private String task;
    private final Bundle result = new Bundle();
    private int frames;
    private long deadline;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        instance = Integer.parseInt(args.getString("instance"));
        task = args.getString("task");
        start();
    }

    @Override public void onStart() {
        try {
            if (instance < 10000 || instance >= 1<<30 || !getTargetContext().getPackageName().equals("org.omaroid.surface"))
                throw new IllegalArgumentException("private test instance required");
            if (!Arrays.asList("probe","reconnect","shortcut","player","desktop","audio","ime","game","extend","mirror").contains(task))
                throw new IllegalArgumentException("unknown test");
            int uid = getTargetContext().getPackageManager().getApplicationInfo("com.termux", 0).uid;
            if (uid == Process.myUid()) throw new IllegalStateException("same UID");
            result.putInt("uid", Process.myUid());
            result.putInt("peer", uid);
            result.putInt("pid", Process.myPid());
            System.loadLibrary("surface");
            deadline = SystemClock.elapsedRealtime()+50000;
            try (SurfaceBridge bridge = new SurfaceBridge(getTargetContext(), uid)) {
                exercise();
            }
            result.putString("outcome", "PASS " + task);
            finish(Activity.RESULT_OK, result);
        } catch (Throwable e) {
            result.putString("failure", e.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private boolean running(Host host) {
        if (SystemClock.elapsedRealtime() >= deadline) throw new AssertionError("Surface timeout");
        if (host.alive()) return true;
        if (!host.success) throw new AssertionError("presenter failed");
        return false;
    }

    private void exercise() throws Exception {
        boolean dual = task.equals("extend") || task.equals("mirror");
        if (task.equals("reconnect")) disconnect();
        try (ImageReader primary = ImageReader.newInstance(1920,1280,PixelFormat.RGBA_8888,4);
             ImageReader other = dual ? ImageReader.newInstance(1280,800,PixelFormat.RGBA_8888,4) : null;
             ImageReader small = ImageReader.newInstance(960,640,PixelFormat.RGBA_8888,4);
             Host host = Mode.BALANCED.start(instance,Process.myUid(),()->{});
             Host external = dual ? new Host(instance+1,Process.myUid(),1280,800,60000,()->{}) : null) {
            host.attach(primary.getSurface());
            if (dual) external.attach(other.getSurface());
            if (!task.equals("reconnect")) sendStatus(1,result);
            if (task.equals("player")) video(host,primary);
            else if (task.equals("game")) game(host,primary);
            else colors(host,primary,small,external,other);
            result.putInt("frames", frames);
            if (!task.equals("player")) result.putString("proof", task.equals("probe") || task.equals("reconnect") ?
                    "PASS green -> restored green -> orange" : "PASS LAB "+task);
        }
    }

    private void disconnect() throws Exception {
        try (ImageReader screen = ImageReader.newInstance(1920,1280,PixelFormat.RGBA_8888,4);
             Host host = Mode.BALANCED.start(instance,Process.myUid(),()->{})) {
            host.attach(screen.getSurface());
            sendStatus(1,result);
            while (running(host)) {
                try (Image image = screen.acquireNextImage()) {
                    if (image == null) { Thread.sleep(2); continue; }
                    if (!Probe.near(Probe.pixel(image,1),0x00aa77)) continue;
                    host.close();
                    host.join();
                    if (host.alive() || !host.success) throw new AssertionError("first presenter did not stop");
                    result.putString("before", "green");
                    return;
                }
            }
            throw new AssertionError("missing first presenter");
        }
    }

    private void colors(Host host, ImageReader target, ImageReader small, Host external, ImageReader other) throws Exception {
        boolean shortcut = task.equals("shortcut"), ime = task.equals("ime"), sent = false;
        boolean dual = external != null, primary = false;
        long first = 0, secondary = 0;
        int stage = 0;
        while (running(host)) {
            long now = SystemClock.elapsedRealtime();
            if (shortcut && !sent && first > 0 && now-first > 2200) {
                if (!host.send(3,125,1) || !host.send(3,48,1) || !host.send(3,48,0) || !host.send(3,125,0))
                    throw new AssertionError("shortcut rejected");
                sent = true;
            }
            if (dual) {
                try (Image image = other.acquireNextImage()) {
                    if (image != null && secondary == 0 && Probe.near(Probe.pixel(image,1),0x00aa77)) secondary = now;
                }
                if (secondary > 0 && now-secondary > 1100) {
                    if (primary != task.equals("mirror")) throw new AssertionError("layout mismatch");
                    result.putBoolean("primaryGreen", primary);
                    external.close();
                    external.join();
                    if (external.alive() || !external.success) throw new AssertionError("unplug failed");
                    dual = false;
                }
            }
            try (Image image = target.acquireNextImage()) {
                if (image == null) { Thread.sleep(2); continue; }
                if (first == 0) first = now;
                frames++;
                int color = Probe.pixel(image,1);
                boolean green = Probe.near(color,0x00aa77), orange = Probe.near(color,0xed7733);
                if (dual) { primary = green; continue; }
                int expected = task.equals("probe") || task.equals("reconnect") ? 0x3344cc : green ? 0x00aa77 : 0xed7733;
                if (!shortcut && !ime && (green || orange) && !Probe.near(Probe.pixel(image,2),expected))
                    throw new AssertionError("lower half damaged");
                if (stage == 0 && green) {
                    if (shortcut) {
                        if (!sent) throw new AssertionError("before Super+B");
                        stage = 2;
                    } else if (ime) {
                        Thread.sleep(180);
                        if (!host.text('P',"하") || !host.text('C',"한글")) throw new AssertionError("IME rejected");
                        stage = 3;
                    } else if (external != null) stage = 2;
                    else {
                        host.attach(null);
                        Thread.sleep(180);
                        target = small;
                        host.attach(target.getSurface());
                        stage = 1;
                    }
                } else if (stage == 1 && green) {
                    if (!host.send(1,16384,16384) || !host.send(3,66,1) || !host.send(5,0,0))
                        throw new AssertionError("F8 rejected");
                    stage = 2;
                } else if (stage == 2 && orange) stage = 3;
            }
        }
        if (stage != 3 || dual) throw new AssertionError("incomplete Surface stage="+stage);
        result.putInt("milestones",stage);
    }

    private void video(Host host, ImageReader screen) throws Exception {
        int last = -1;
        long start = 0, end = 0;
        while (running(host)) {
            try (Image image = screen.acquireNextImage()) {
                if (image == null) { Thread.sleep(2); continue; }
                frames++;
                int id = BrowserProbe.identify(image);
                if (id < 0 || id == last) continue;
                if (id != last+1) throw new AssertionError("video sequence " + last + " -> " + id);
                end = System.nanoTime();
                if (id == 0) start = end;
                last = id;
            }
        }
        if (last != 59) throw new AssertionError("video last="+last);
        result.putString("markers", "BROWSER SURFACE first=0 last=" + last + " distinct=" + (last+1));
        result.putString("interval", "PLAYER SURFACE elapsed_ns=" + (end-start));
    }

    private void game(Host host, ImageReader screen) throws Exception {
        int last = 0, changes = 0;
        while (running(host)) {
            try (Image image = screen.acquireNextImage()) {
                if (image == null) { Thread.sleep(2); continue; }
                frames++;
                int color = LabProbe.marker(image);
                int next = Probe.near(color,0x18e4bc) ? 1 : Probe.near(color,0xff6048) ? 2 : 0;
                if (next != 0 && next != last) { changes++; last = next; }
            }
        }
        if (changes < 4) throw new AssertionError("game marker");
        result.putInt("changes",changes);
    }
}
