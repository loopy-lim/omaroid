package dev.loopy.desktop;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Surface;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/** A started service owns the guest and host; an Activity owns only its attachment. */
public final class DesktopSessionService extends Service {
    private static DesktopSessionService current;
    static DesktopSessionService current() { return current; }
    public static final String ACTION_STOP = "dev.loopy.desktop.STOP_SESSION";
    private static final String ACTION_STOP_MICROPHONE = "dev.loopy.desktop.STOP_MICROPHONE";
    private static final String CHANNEL = "desktop_session";
    private static final int NOTIFICATION = 100;
    public final class LocalBinder extends Binder {
        public DesktopSessionService service() { return DesktopSessionService.this; }
    }
    private final LocalBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<TerminalController.Listener> listeners = new LinkedHashSet<>();
    private TerminalController controller;
    private RuntimeDns dns;
    private AndroidInsideHostController inside;
    private DesktopMicrophone microphone;
    private String microphoneToken = "";
    private final ArrayList<DesktopMicrophone> retiringMicrophones = new ArrayList<>();
    private boolean microphoneForeground;
    private volatile boolean hostRunning;
    private boolean stopping, destroyed;
    private boolean needsRestart;
    private DisplayProfile pendingStart;
    private PreparedDesktop pendingPrepared;
    private DisplayProfile profile = DisplayProfile.DESKTOP;
    private volatile String status = "Linux 데스크톱을 시작할 준비가 되었습니다.";

    @Override public void onCreate() {
        super.onCreate();
        current = this;
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL, "Linux 데스크톱 세션", NotificationManager.IMPORTANCE_LOW));
        foreground();
        try { dns = new RuntimeDns(this); }
        catch (java.io.IOException unavailable) { /* Offline desktop startup remains available. */ }
        controller = new TerminalController(this, text -> {
            publish(text);
            if (!controller.running() && !controller.preparing() && hostRunning && !stopping && !destroyed) finishSession(false);
        });
        inside = new AndroidInsideHostController(this);
        main.post(health);
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) stopSession();
        else if (intent != null && ACTION_STOP_MICROPHONE.equals(intent.getAction())) stopMicrophone();
        else foreground();
        // Process death cannot preserve Linux memory; do not silently pretend to resume.
        return START_NOT_STICKY;
    }
    @Override public IBinder onBind(Intent intent) { return binder; }
    public void addListener(TerminalController.Listener listener) {
        listeners.add(listener); listener.status(status);
    }
    public void removeListener(TerminalController.Listener listener) { listeners.remove(listener); }
    public String status() { return status; }
    public String desktopToken() { return controller == null ? "" : controller.desktopToken(); }
    public boolean running() { return controller != null && controller.running() && hostRunning; }
    public boolean hostRunning() { return hostRunning; }
    public DisplayProfile profile() { return profile; }
    public boolean needsRestart() { return needsRestart; }
    public boolean stopping() { return stopping; }
    public boolean preparing() { return controller != null && controller.preparing(); }
    AndroidInsideHostController insideHost() { return inside; }
    void reconcileInside() {
        if (inside != null && !stopping && !destroyed)
            inside.reconcile(running() && profile == DisplayProfile.OMARCHY ? desktopToken() : null);
    }

    /** Launcher binds the active endpoint; preparing a candidate cannot replace the current one. */
    public void bindMicrophone(String token, Path directory) {
        main.post(() -> {
            if (destroyed || stopping || profile != DisplayProfile.OMARCHY || !token.equals(desktopToken())) return;
            retireMicrophone();
            try {
                DesktopMicrophoneAndroid factory = new DesktopMicrophoneAndroid(this, directory, token);
                microphone = new DesktopMicrophone(token, factory, ignored -> main.post(this::refreshMicrophone));
                microphoneToken = token;
            } catch (Exception unavailable) { microphone = null; microphoneToken = ""; }
            refreshMicrophone();
        });
    }
    public void unbindMicrophone(String token) {
        main.post(() -> { if (microphoneToken.equals(token)) { retireMicrophone(); refreshMicrophone(); } });
    }
    String microphoneStatus() { return microphone == null ? "unavailable" : microphone.state(); }
    boolean microphoneAvailable() { return microphone != null && running() && !stopping; }
    boolean microphoneActive() { return microphone != null && microphone.active(); }
    long requestMicrophoneConsent(String token, boolean visible) {
        return microphone != null && running() && !stopping && microphoneToken.equals(token)
            ? microphone.request(token, visible) : 0;
    }
    void cancelMicrophoneConsent(long ticket, String token) {
        if (microphone != null && microphoneToken.equals(token)) microphone.cancel(ticket);
    }
    boolean approveMicrophoneConsent(long ticket, String token, boolean visible) {
        boolean permission = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (microphone == null || !running() || stopping || !microphoneToken.equals(token)
                || !microphone.mayAuthorize(ticket, token, visible, permission)) return false;
        try {
            microphoneForeground = true;
            foreground(); // Promote from the visible, granted Activity before AudioRecord can be created.
            if (microphone.authorize(ticket, token, visible, permission)) return true;
        } catch (RuntimeException unavailable) { microphone.cancel(ticket); }
        microphoneForeground = false; refreshMicrophone();
        return false;
    }
    void stopMicrophone() { if (microphone != null) microphone.stop(); refreshMicrophone(); }
    private void retireMicrophone() {
        if (microphone != null) { microphone.close(); retiringMicrophones.add(microphone); }
        microphone = null; microphoneToken = "";
    }
    private void refreshMicrophone() {
        retiringMicrophones.removeIf(value -> !value.active());
        microphoneForeground = microphoneActive() || !retiringMicrophones.isEmpty();
        if (!destroyed) foreground();
    }

    /** A user action may restart a finished session; background polling may not. */
    public void restart(DisplayProfile requested) {
        if (destroyed) return;
        if (controller.running() && profile == requested && !stopping) {
            controller.cancelPreparation(); clearPrepared(); pendingStart = null;
            publish("Linux " + profile.label + " 세션으로 돌아왔습니다."); return;
        }
        if (stopping) { pendingStart = requested; return; }
        if (controller.cleanupPending()) {
            pendingStart = requested;
            finishSession(true);
            return;
        }
        needsRestart = false;
        prepare(requested);
    }

    public void start(DisplayProfile requested) {
        if (destroyed || stopping || needsRestart) return;
        if (controller.running()) {
            if (profile != requested) publish("현재 Linux 세션을 종료한 뒤 다른 세션을 시작하세요.");
            return;
        }
        if (!controller.preparing()) prepare(requested);
    }

    private void prepare(DisplayProfile requested) {
        clearPrepared();
        try {
            startService(new Intent(this, DesktopSessionService.class)); foreground(); ensureHost(1280, 720);
            controller.prepare(requested, value -> {
                if (destroyed) { value.close(); return; }
                if (controller.running()) { pendingPrepared = value; finishSession(true); }
                else activate(value);
            }, error -> {
                publish(error + (controller.running() ? " · 현재 세션을 유지했습니다." : " · 설치와 설정을 확인한 뒤 다시 시도하세요."));
                if (!controller.running()) finishSession(false);
            });
            publish("Linux " + requested.label + "을 준비하는 중…");
        } catch (Exception error) { publish("Linux 준비 오류: " + error.getMessage()); }
    }

    private void activate(PreparedDesktop value) {
        try {
            ensureHost(1280, 720);
            needsRestart = false; profile = value.profile;
            DesktopPreferences.profile(this, profile);
            controller.startPrepared(value);
        } catch (Exception error) {
            value.close(); publish("Linux 시작 오류: " + error.getMessage()); finishSession(false);
        }
    }

    private void clearPrepared() {
        if (pendingPrepared != null) { pendingPrepared.close(); pendingPrepared = null; }
    }

    public long attach(Surface surface, int width, int height) {
        if (destroyed || stopping || !surface.isValid() || width <= 0 || height <= 0) return 0;
        ensureHost(width,height);
        return NativeBridge.attachSurface(surface);
    }
    public void detach(long token) {
        if (token != 0) NativeBridge.detachSurface(token);
    }
    public boolean attachmentActive(long token) { return token != 0 && hostRunning && NativeBridge.surfaceToken() == token; }
    public void stopSession() { pendingStart = null; clearPrepared(); controller.cancelPreparation(); finishSession(true); }
    private void ensureHost(int width, int height) {
        if (hostRunning) return;
        File directory = new File(getFilesDir(), "wayland");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("Wayland directory unavailable");
        hostRunning = NativeBridge.startHeadless(new File(directory,"wayland-0").toString(),width,height);
        if (!hostRunning) throw new IllegalStateException(NativeBridge.diagnostics());
    }
    private void finishSession(boolean explicit) {
        if (stopping || controller == null) return;
        stopping = true;
        retireMicrophone(); refreshMicrophone();
        needsRestart = true;
        if (explicit) publish("Linux 세션을 종료하는 중…");
        if (inside != null) inside.stop(clean -> {
            if (clean) finishGuest(explicit);
            else { stopping = false; publish("Android 내부 브로커 정리를 확인할 수 없어 Linux 세션 종료를 보류했습니다."); }
        });
        else finishGuest(explicit);
    }
    private void finishGuest(boolean explicit) {
        controller.stopAsync(() -> { NativeBridge.stop(); hostRunning = false; }, () -> {
            stopping = false;
            if (hostRunning) return; // Termination failed; retain owner/notification for retry.
            if (pendingPrepared != null && !destroyed && pendingStart == null) {
                PreparedDesktop next = pendingPrepared; pendingPrepared = null;
                activate(next); return;
            }
            clearPrepared();
            if (pendingStart != null && !destroyed) {
                DisplayProfile next = pendingStart; pendingStart = null;
                needsRestart = false; start(next); return;
            }
            if (explicit) publish("Linux 세션 종료");
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        });
    }
    private final Runnable health = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            reconcileInside();
            if (hostRunning && !stopping && !NativeBridge.diagnostics().startsWith("running:")) {
                publish("화면 호스트 오류: " + NativeBridge.diagnostics());
                finishSession(false);
            }
            main.postDelayed(this,500);
        }
    };
    private void publish(String text) {
        status = text;
        if (!destroyed) foreground();
        for (TerminalController.Listener listener : new LinkedHashSet<>(listeners)) listener.status(text);
    }
    private void foreground() {
        Intent open = new Intent(this,MainActivity.class);
        PendingIntent content = PendingIntent.getActivity(this,0,open,PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this,1,new Intent(this,DesktopSessionService.class).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this,CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Loopy Desktop")
            .setContentText(status).setContentIntent(content).setOngoing(true)
            .addAction(new Notification.Action.Builder(null,"Linux 세션 종료",stop).build()).build();
        if (microphoneForeground) {
            PendingIntent micStop = PendingIntent.getService(this,2,new Intent(this,DesktopSessionService.class).setAction(ACTION_STOP_MICROPHONE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String micState = microphoneStatus();
            String micTitle = "recording".equals(micState) ? "마이크 입력 사용 중"
                : "armed".equals(micState) || "starting".equals(micState) ? "마이크 입력 대기" : "마이크 입력 종료 중";
            notification = new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Loopy Desktop · " + micTitle).setContentText(status).setContentIntent(content).setOngoing(true)
                .addAction(new Notification.Action.Builder(null,"마이크 중지",micStop).build())
                .addAction(new Notification.Action.Builder(null,"Linux 세션 종료",stop).build()).build();
        }
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            | (microphoneForeground ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0));
        else startForeground(NOTIFICATION,notification);
    }
    @Override public void onDestroy() {
        if (current == this) current = null;
        destroyed = true;
        retireMicrophone();
        clearPrepared();
        if (dns != null) { dns.close(); dns = null; }
        main.removeCallbacks(health);
        listeners.clear();
        if (inside != null) inside.stop(clean -> {
            if (clean && controller != null) {
                controller.stopAsync(() -> { NativeBridge.stop(); hostRunning = false; }, () -> controller.close());
            }
            inside.close();
        });
        else if (controller != null) controller.stopAsync(() -> { NativeBridge.stop(); hostRunning = false; }, controller::close);
        super.onDestroy();
    }
}
