package org.omaroid.surface;

import android.content.*;
import android.os.*;
import java.io.File;
import java.nio.file.*;
import java.security.SignatureException;

final class RemoteCheck {
    static void offline(Context app,Bundle result) throws Exception {
        Path scratch=Files.createTempDirectory(app.getCacheDir().toPath(),"damaged-editor-");
        Context isolated=new ContextWrapper(app) {
            @Override public File getFilesDir() { return scratch.toFile(); }
            @Override public SharedPreferences getSharedPreferences(String name,int mode) {
                return super.getSharedPreferences("editor-check",mode);
            }
        };
        SharedPreferences prefs=RemoteImages.preferences(isolated);
        try {
            SharedPreferences active=RemoteImages.preferences(app);
            String original=RemoteImages.active(active);
            prefs.edit().clear().putString("active",active.getString("active",null)).putString("activeUrl",RemoteImages.LOCAL)
                    .putBoolean("activeTools",true).putBoolean("activeEditor",true).apply();
            ImageStore.Progress noNetwork=(s,n)->{ throw new AssertionError("Unexpected download"); };
            RemoteImages remote=new RemoteImages(isolated,noNetwork,()->false);
            Path broken=Files.createDirectory(scratch.resolve("editor-"+CodeEditor.SHA));
            Files.write(broken.resolve(".ready"),CodeEditor.SHA.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            try { CodeEditor.install(scratch.toFile(),scratch.toFile(),"",remote,noNetwork,()->false); throw new AssertionError("Damaged editor accepted"); }
            catch (java.io.IOException expected) { if (!"VS Code installation required".equals(expected.getMessage())) throw expected; }
            prefs.edit().remove("url").putBoolean("repair",true).putBoolean("update",true).apply();
            RemoteImages.useBase(prefs);
            RemoteImages base=new RemoteImages(isolated,noNetwork,()->false);
            if (base.requested || base.editor || base.tools || !original.equals(RemoteImages.active(prefs)) || !Files.exists(broken)) throw new AssertionError("Offline recovery");
            result.putBoolean("damagedEditorBypassed",true);
        } finally {
            prefs.edit().clear().apply();
            ImageStore.remove(scratch);
        }
    }

    static void run(Context app, String task, Bundle result) throws Exception {
        Path scratch=Files.createTempDirectory(app.getCacheDir().toPath(),"fresh-");
        Context context=new ContextWrapper(app) {
            @Override public File getFilesDir() { return scratch.toFile(); }
            @Override public SharedPreferences getSharedPreferences(String name,int mode) {
                return super.getSharedPreferences("isolated-check",mode);
            }
        };
        SharedPreferences prefs=RemoteImages.preferences(context);
        try {
            prefs.edit().clear().putString("url",RemoteImages.LOCAL).putBoolean("tools",task.equals("incremental")).apply();
            ImageStore.Progress listener=(step,n)->{
                if (n==0 || n==100) result.putLong(step+n,SystemClock.elapsedRealtimeNanos());
            };
            long started=SystemClock.elapsedRealtimeNanos();
            RemoteImages remote;
            try { remote=new RemoteImages(context,listener,()->false); }
            catch (SignatureException e) {
                if (!task.equals("reject")) throw e;
                result.putBoolean("rejected",true);
                return;
            }
            if (task.equals("reject")) throw new AssertionError("Untrusted catalog accepted");
            if (task.equals("restore")) {
                remote.activate();
                String original=RemoteImages.active(prefs);
                prefs.edit().putString("active","v1:bad!").apply();
                try { new RemoteImages(context,listener,()->false); throw new AssertionError("Damaged catalog accepted"); }
                catch (IllegalArgumentException expected) {}
                prefs.edit().putBoolean("update",true).putBoolean("repair",true).apply();
                new RemoteImages(context,listener,()->false).activate();
                if (!original.equals(RemoteImages.active(prefs))) throw new AssertionError("Lost version");
                prefs.edit().putString("active","v1:bad!").putBoolean("update",true).putBoolean("repair",true)
                        .putInt("floor",Integer.parseInt(original.split("\n")[2])+1).apply();
                try { new RemoteImages(context,listener,()->false); throw new AssertionError("Repair downgrade accepted"); }
                catch (SignatureException expected) { if (!"Version conflict".equals(expected.getMessage())) throw expected; }
                result.putBoolean("restored",true);
                return;
            }
            if (task.equals("rollback")) {
                remote.activate();
                String signed=RemoteImages.active(prefs);
                prefs.edit().putString("active",RemoteImages.preferences(app).getString("active",null)).putBoolean("update",true).apply();
                if (RemoteImages.active(prefs).equals(signed)) throw new AssertionError("Requires older server");
                try { new RemoteImages(context,listener,()->false); throw new AssertionError("Rollback accepted"); }
                catch (SignatureException expected) {
                    if (!"Version conflict".equals(expected.getMessage())) throw expected;
                    result.putBoolean("rejected",true);
                    return;
                }
            }
            ImageStore images=new ImageStore(app.getAssets(),scratch.toFile(),listener,()->false);
            images.source(remote);
            if (task.equals("corrupt")) {
                try { images.install("desktop","surface"); throw new AssertionError("Corrupt download accepted"); }
                catch (SignatureException expected) {
                    if (!"Layer digest".equals(expected.getMessage())) throw expected;
                    if (new File(scratch.toFile(),"downloads").list().length!=0 || scratch.toFile().listFiles(f->f.getName().startsWith("desktop-")).length!=0)
                        throw new AssertionError("Corrupt data retained");
                    result.putBoolean("rejected",true);
                    return;
                }
            }
            if (task.equals("repair")) {
                File desktop=images.install("desktop","surface");
                remote.activate();
                Path marker=desktop.toPath().resolve(".ready");
                Path home=Files.createDirectory(scratch.resolve("home"));
                Path sentinel=Files.write(home.resolve("keep"),new byte[]{9});
                String active=RemoteImages.active(prefs);
                Files.delete(marker);
                images.source(new RemoteImages(context,listener,()->false));
                try { images.install("desktop","surface"); throw new AssertionError("Missing receipt accepted"); }
                catch (java.io.IOException expected) { if (!expected.getMessage().startsWith("Invalid installed image")) throw expected; }
                prefs.edit().putBoolean("repair",true).putBoolean("update",true).apply();
                images.source(new RemoteImages(context,listener,()->false));
                if (!images.install("desktop","surface").equals(desktop) || !new File(desktop,".ready").isFile()) throw new AssertionError("Repair failed");
                File[] saved=scratch.toFile().listFiles(f->f.getName().startsWith(".damaged-desktop-"));
                if (saved.length!=1 || !new File(saved[0],"Hyprland").isFile()) throw new AssertionError("Damaged image not retained");
                Path file=desktop.toPath().resolve("start.sh");
                long identity=android.system.Os.stat(file.toString()).st_ino;
                images.install("desktop","surface");
                if (identity!=android.system.Os.stat(file.toString()).st_ino) throw new AssertionError("Healthy image replaced");
                byte[] original=Files.readAllBytes(file);
                Files.write(file,new byte[]{0},StandardOpenOption.WRITE);
                images.install("desktop","surface");
                if (!java.util.Arrays.equals(Files.readAllBytes(file),original) || !active.equals(RemoteImages.active(prefs))
                        || !java.util.Arrays.equals(Files.readAllBytes(sentinel),new byte[]{9})
                        || scratch.toFile().listFiles(f->f.getName().startsWith(".damaged-desktop-")).length!=2)
                    throw new AssertionError("File recovery failed");
                result.putBoolean("repaired",true);
                return;
            }
            File root=images.install("arch","arch");
            File kit=images.install("desktop","surface");
            result.putLong("installNs",SystemClock.elapsedRealtimeNanos()-started);
            if (!new File(root,"usr/bin/bash").canExecute() || !new File(kit,"Hyprland").canExecute()) throw new AssertionError("Incomplete install");
            if (!root.equals(images.install("arch","arch")) || !kit.equals(images.install("desktop","surface"))) throw new AssertionError("Image lost");
            if (task.equals("incremental")) {
                File tools=images.install("tools","tools");
                remote.activate();
                Path file=kit.toPath().resolve("start.sh");
                byte[] original=Files.readAllBytes(file);
                Files.delete(file);
                Path home=Files.createDirectory(scratch.resolve("home"));
                Path sentinel=Files.write(home.resolve("keep"),new byte[]{9});
                images.source(new RemoteImages(context,listener,()->false));
                try { images.install("desktop","surface"); throw new AssertionError("Missing file accepted offline"); }
                catch (java.io.IOException expected) { if (!expected.getMessage().startsWith("Invalid installed image")) throw expected; }
                prefs.edit().putBoolean("update",true).apply();
                result.remove("download-surface100");
                ImageStore.Progress selective=(step,n)->{
                    if (step.equals("download-arch") || step.equals("download-tools")) throw new AssertionError("Unneeded download");
                    listener.update(step,n);
                };
                images.source(new RemoteImages(context,selective,()->false));
                if (!root.equals(images.install("arch","arch")) || !tools.equals(images.install("tools","tools"))
                        || !kit.equals(images.install("desktop","surface")) || !result.containsKey("download-surface100") || !java.util.Arrays.equals(Files.readAllBytes(file),original)
                        || !java.util.Arrays.equals(Files.readAllBytes(sentinel),new byte[]{9})
                        || scratch.toFile().listFiles(f->f.getName().startsWith(".damaged-desktop-")).length!=1)
                    throw new AssertionError("Selective update failed");
            }
        } finally {
            prefs.edit().clear().apply();
            ImageStore.remove(scratch);
        }
    }
}
