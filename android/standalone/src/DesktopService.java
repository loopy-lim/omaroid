package org.omaroid.surface;

import android.app.*;
import android.content.Intent;
import android.os.*;

public final class DesktopService extends Service {
    final class Session extends Binder {
        void observe(ImageStore.Progress client) {
            observer = client;
            if (client!=null) client.update(stage,percent);
        }
        void detach(ImageStore.Progress client) { if (observer==client) observer=null; }
        String stage() { return stage; }
        boolean hasFileBrowser() { return runtime!=null && runtime.fileBrowser; }
        boolean hasDesk() { return runtime!=null && runtime.desk; }
        WaylandClipboard clipboard() { return runtime==null ? null : runtime.clipboard; }
        java.util.Set<String> obsolete() { return runtime==null ? java.util.Collections.emptySet() : runtime.obsolete; }
        void end() { if (runtime!=null) runtime.stop(); }
    }

    private final Session session = new Session();
    private final Handler main = new Handler(Looper.getMainLooper());
    private ImageStore.Progress observer;
    private DesktopRuntime runtime;
    private String stage = "prepare";
    private int percent;

    @Override public IBinder onBind(Intent intent) { return session; }

    private void publish(String name, int value) {
        main.post(() -> {
            stage=name;
            percent=value;
            if (observer!=null) observer.update(name,value);
            if (name.equals("done") || name.equals("failed")) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (runtime!=null) return START_NOT_STICKY;
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("session","데스크톱",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,SoloActivity.class),PendingIntent.FLAG_IMMUTABLE);
        startForeground(1,new Notification.Builder(this,"session").setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Omaroid").setContentText("Linux 데스크톱으로 돌아가기").setOngoing(true).setContentIntent(open).build());
        runtime=new DesktopRuntime(this,this::publish);
        new Thread(() -> {
            try {
                int code=runtime.run("");
                publish(code==0 ? "done" : "failed",code);
            } catch (Exception failure) {
                android.util.Log.e("Omaroid","Desktop setup",failure);
                publish("failed",getFilesDir().getUsableSpace()<5000000000L ? -2 : -1);
            }
        },"Desktop").start();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        observer=null;
        if (runtime!=null) runtime.stop();
        super.onDestroy();
    }
}
