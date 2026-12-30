package org.omaroid.surface;

import android.app.*;
import android.content.*;
import android.os.*;
import android.webkit.*;
import android.widget.EditText;
import java.util.concurrent.*;
import java.nio.file.*;
import java.io.File;

final class LauncherCheck implements Application.ActivityLifecycleCallbacks {
    private final CountDownLatch opened=new CountDownLatch(1), closed=new CountDownLatch(1);
    private SoloActivity desktop;
    private final CountDownLatch homeOpened=new CountDownLatch(1);
    private HomeActivity home;

    @Override public void onActivityCreated(Activity a,Bundle b) {
        if (a instanceof SoloActivity) { desktop=(SoloActivity)a; opened.countDown(); }
        if (a instanceof HomeActivity) { home=(HomeActivity)a; homeOpened.countDown(); }
    }
    @Override public void onActivityDestroyed(Activity a) { if (desktop==a) closed.countDown(); }
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityResumed(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a,Bundle b) {}

    void run(Instrumentation check, Bundle result) throws Exception {
        run(check,result,false);
    }

    void run(Instrumentation check,Bundle result,boolean manage) throws Exception {
        Application app=(Application)check.getTargetContext().getApplicationContext();
        app.registerActivityLifecycleCallbacks(this);
        try {
            Intent intent=app.getPackageManager().getLaunchIntentForPackage(app.getPackageName());
            if (intent==null || !SoloActivity.class.getName().equals(intent.getComponent().getClassName())) throw new AssertionError("Missing icon");
            long start=SystemClock.elapsedRealtimeNanos();
            app.startActivity(intent);
            if (!opened.await(15,TimeUnit.SECONDS)) throw new AssertionError("Activity not started");
            String[] state={""};
            for (int i=0;i<42000;i++) {
                check.runOnMainSync(()->state[0]=desktop.sessionStage());
                if (state[0].equals("ready") || state[0].equals("failed")) break;
                Thread.sleep(25);
            }
            if (!state[0].equals("ready")) throw new AssertionError("Launch: "+state[0]);
            result.putLong("readyNs",SystemClock.elapsedRealtimeNanos()-start);
            File base=app.getFilesDir();
            File[] arch=base.listFiles(f->f.getName().matches("arch-[a-f0-9]{64}"));
            result.putInt("images",arch.length);
            result.putBoolean("persistentTheme",Files.isSymbolicLink(new File(base,"home/.local/state/omarchy/current/background").toPath()));
            result.putString("launcher",state[0]);
            result.putBoolean("windowFocus",desktop.hasWindowFocus());
            if (manage) {
                check.runOnMainSync(desktop::endForFiles);
                if (!homeOpened.await(20,TimeUnit.SECONDS)) throw new AssertionError("File manager not opened");
                check.waitForIdleSync();
                result.putBoolean("filesOpened",true);
            }
        } finally {
            if (home!=null) check.runOnMainSync(home::finish);
            if (desktop!=null && closed.getCount()!=0) check.runOnMainSync(()->{
                if (desktop.sessionStage().equals("failed")) desktop.finish();
                else desktop.endSession();
            });
            boolean finished=desktop==null || closed.await(15,TimeUnit.SECONDS);
            app.unregisterActivityLifecycleCallbacks(this);
            if (!finished) throw new AssertionError("Desktop did not finish");
        }
    }

    static void upgrade(Instrumentation check,Bundle result) throws Exception {
        Context app=check.getTargetContext();
        File base=app.getFilesDir();
        File[] images=base.listFiles(f->f.getName().matches("arch-[a-f0-9]{64}"));
        if (images==null || images.length!=1 || app.getSharedPreferences("images",Context.MODE_PRIVATE).contains("approved"))
            throw new AssertionError("Not a clean fixture session");
        String key=(java.util.UUID.randomUUID().toString()+java.util.UUID.randomUUID()).replace("-","");
        Path old=Files.createDirectory(base.toPath().resolve("arch-"+key));
        Files.write(old.resolve(".ready"),key.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        Path file=Files.createTempFile(new File(base,"home").toPath(),".check-",".txt");
        try {
            Files.write(file,new byte[]{7,9});
            if (!app.getSharedPreferences("images",Context.MODE_PRIVATE).edit().putStringSet("approved",java.util.Collections.singleton("arch-"+key)).commit()) throw new AssertionError("Cleanup request");
            new LauncherCheck().run(check,result);
            if (result.getInt("images")!=1 || Files.exists(old) || !images[0].isDirectory() || !java.util.Arrays.equals(Files.readAllBytes(file),new byte[]{7,9})) throw new AssertionError("Upgrade retention");
            result.putBoolean("homeRetained",true);
        } finally { Files.delete(file); }
    }

    static void web(Instrumentation check, Bundle result) throws Exception {
        CountDownLatch loaded=new CountDownLatch(1);
        WebView[] created=new WebView[1];
        check.runOnMainSync(()->{
            Context app=check.getTargetContext();
            WebView web=created[0]=new WebView(app);
            BrowserActivity.configure(web,new EditText(app));
            web.setWebChromeClient(new WebChromeClient() {
                @Override public void onReceivedTitle(WebView view,String title) {
                    if ("Omaroid offline 42".equals(title)) loaded.countDown();
                }
            });
            web.loadData("<script>document.title='Omaroid offline '+(6*7)</script>","text/html","utf-8");
        });
        try {
            if (!loaded.await(20,TimeUnit.SECONDS)) throw new AssertionError("Local WebView");
            result.putString("provider",WebView.getCurrentWebViewPackage().versionName);
        } finally { check.runOnMainSync(created[0]::destroy); }
    }
}
