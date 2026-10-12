package dev.loopy.desktop;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/** A foreground owner lets installation survive setup Activity rotation or dismissal. */
public final class OmarchyInstallService extends Service {
    public static final String INSTALL = "dev.loopy.desktop.INSTALL_OMARCHY";
    public static final String CANCEL = "dev.loopy.desktop.CANCEL_OMARCHY";
    private static final String CHANNEL = "omarchy_install";
    private static final int NOTIFICATION = 101;
    public final class LocalBinder extends Binder { public OmarchyInstallService service() { return OmarchyInstallService.this; } }
    private final LocalBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<OmarchyInstallJob.Listener> listeners = new LinkedHashSet<>();
    private OmarchyInstallJob job;
    private OmarchyRuntimeCatalog catalog;
    private CancellationSignal signal;
    private Uri selected;
    private boolean releaseGrant, destroyed;
    private OmarchyInstallJob.Snapshot current = new OmarchyInstallJob.Snapshot(OmarchyInstallJob.State.IDLE,
        "설치 파일을 선택해 주세요.", 0, null, 0);

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel(CHANNEL, "Omarchy 설치", NotificationManager.IMPORTANCE_LOW));
        try { OmarchyDocumentGrant.recover(this); }
        catch (IOException | RuntimeException unavailable) {
            current = new OmarchyInstallJob.Snapshot(OmarchyInstallJob.State.FAILED,
                "이전 설치 파일의 접근권한을 정리하지 못했습니다. 이 화면을 다시 열어 주세요.", 0, null, 0);
            return;
        }
        try {
            catalog = OmarchyRuntimeCatalog.read(getAssets().open("omarchy-runtime.properties"));
            Path installed = ArchRootfsInstaller.installedVersion(getFilesDir().toPath(), catalog.spec);
            if (installed != null) current = new OmarchyInstallJob.Snapshot(OmarchyInstallJob.State.READY,
                "Omarchy 설치 완료 · 새 Linux 세션 연결을 준비하고 있습니다.", 100, installed, 0);
            job = new OmarchyInstallJob(getFilesDir().toPath(), catalog.spec, snapshot -> main.post(() -> changed(snapshot)));
        } catch (IOException | RuntimeException invalid) {
            current = new OmarchyInstallJob.Snapshot(OmarchyInstallJob.State.FAILED,
                "설치 정보를 확인하지 못했습니다. 앱 업데이트와 설치 파일을 확인해 주세요.", 0, null, 0);
        }
    }
    @Override public IBinder onBind(Intent intent) { return binder; }
    public OmarchyInstallJob.Snapshot snapshot() {
        OmarchyInstallJob.Snapshot actual = job == null ? null : job.snapshot();
        return actual != null && actual.revision > current.revision ? actual : current;
    }
    public void addListener(OmarchyInstallJob.Listener listener) { listeners.add(listener); listener.changed(snapshot()); }
    public void removeListener(OmarchyInstallJob.Listener listener) { listeners.remove(listener); }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null) return START_NOT_STICKY;
        if (CANCEL.equals(intent.getAction())) {
            if (job != null) job.cancel();
            if (signal != null) signal.cancel();
            return START_NOT_STICKY;
        }
        // startForegroundService requires a notification even for a rejected request.
        foreground(current);
        Uri uri = intent.getData();
        if (!INSTALL.equals(intent.getAction()) || uri == null || !"content".equals(uri.getScheme())
                || job == null || job.snapshot().active()) {
            if (job == null || !job.snapshot().active()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
            return START_NOT_STICKY;
        }
        try { releaseGrant = OmarchyDocumentGrant.acquire(this, uri); }
        catch (IOException | RuntimeException unavailable) {
            changed(new OmarchyInstallJob.Snapshot(OmarchyInstallJob.State.FAILED,
                "설치 파일의 읽기권한을 받지 못했습니다. 저장 공간과 파일을 확인해 다시 선택해 주세요.", 0, null,
                current.revision + 1));
            return START_NOT_STICKY;
        }
        selected = uri;
        signal = new CancellationSignal();
        job.start(() -> {
            AssetFileDescriptor descriptor = getContentResolver().openAssetFileDescriptor(uri, "r", signal);
            if (descriptor == null) throw new IOException("Selected document is unavailable");
            try { return descriptor.createInputStream(); }
            catch (IOException | RuntimeException failure) {
                try { descriptor.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        });
        return START_NOT_STICKY;
    }

    private void changed(OmarchyInstallJob.Snapshot snapshot) {
        if (destroyed || snapshot.revision < current.revision) return;
        current = snapshot;
        if (!current.active() && !releaseSelected()) current = new OmarchyInstallJob.Snapshot(OmarchyInstallJob.State.FAILED,
            "설치 파일의 접근권한을 정리하지 못했습니다. 이 화면을 다시 열어 주세요.", current.readPercent,
            current.installedRoot, current.revision + 1);
        for (OmarchyInstallJob.Listener listener : new LinkedHashSet<>(listeners))
            try { listener.changed(current); } catch (RuntimeException detached) { listeners.remove(listener); }
        if (current.active()) foreground(current);
        else {
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf();
        }
    }
    private void foreground(OmarchyInstallJob.Snapshot snapshot) {
        Intent open = new Intent(this, OmarchySetupActivity.class);
        PendingIntent content = PendingIntent.getActivity(this, 30, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent cancel = PendingIntent.getService(this, 31, new Intent(this, OmarchyInstallService.class).setAction(CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Omarchy 설치").setContentText(snapshot.message).setContentIntent(content)
            .setOngoing(snapshot.active()).setOnlyAlertOnce(true);
        if (snapshot.active()) builder.setProgress(100, snapshot.readPercent, snapshot.readPercent == 0)
            .addAction(new Notification.Action.Builder(null, "설치 취소", cancel).build());
        Notification notification = builder.build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIFICATION, notification);
    }
    private boolean releaseSelected() {
        boolean released = !releaseGrant || selected == null || release(selected);
        selected = null; releaseGrant = false;
        return released;
    }
    private boolean release(Uri uri) {
        try { return OmarchyDocumentGrant.releaseOwned(this, uri); }
        catch (IOException | RuntimeException unavailable) { return false; } // Keep the durable record for recovery.
    }
    @Override public void onDestroy() {
        destroyed = true;
        if (job != null) job.cancel();
        if (signal != null) signal.cancel();
        releaseSelected(); listeners.clear(); main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
