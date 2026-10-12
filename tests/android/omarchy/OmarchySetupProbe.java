package dev.loopy.desktop;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Executes actual production setup/service/JNI on a newly owned Android VM. */
public final class OmarchySetupProbe extends Instrumentation {
    private OmarchySetupActivity activity;
    private OmarchyInstallService service;
    private final CountDownLatch connected = new CountDownLatch(1);
    private final List<String> checks = new ArrayList<>();
    private final ServiceConnection binding = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((OmarchyInstallService.LocalBinder)binder).service(); connected.countDown();
        }
        public void onServiceDisconnected(ComponentName name) { service = null; }
    };
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
    @Override public void onStart() {
        JSONObject report = new JSONObject(); Bundle result = new Bundle();
        try {
            Context context = getTargetContext();
            report.put("uid", Process.myUid());
            report.put("selinux", new String(Files.readAllBytes(java.nio.file.Paths.get("/proc/self/attr/current")),
                StandardCharsets.UTF_8).trim());
            require(Process.myUid() >= 10000, "app UID");
            Path files = context.getFilesDir().toPath();
            OmarchyRuntimeCatalog catalog = OmarchyRuntimeCatalog.read(context.getAssets().open("omarchy-runtime.properties"));
            Path direct = files.resolve("public-core-only-fixture"); Files.createDirectory(direct);
            try (java.io.InputStream source = context.getContentResolver().openInputStream(
                    Uri.parse("content://" + context.getPackageName() + ".fixture/valid"))) {
                require(ArchRootfsInstaller.install(direct, source, catalog.spec) != null, "direct actual Android install");
            }
            waitWriterClosed(); checks.add("direct actual ContentResolver/JNI install");
            Path sentinel = files.resolve("public-existing-home-fixture");
            Files.createDirectory(sentinel); Files.write(sentinel.resolve("keep"), "PUBLIC_HOME".getBytes(StandardCharsets.UTF_8));
            activity = (OmarchySetupActivity)startActivitySync(new Intent(context, OmarchySetupActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            runOnMainSync(() -> require(context.bindService(new Intent(context, OmarchyInstallService.class),
                binding, Context.BIND_AUTO_CREATE), "bind install service"));
            require(connected.await(10, TimeUnit.SECONDS), "private service binder");
            install("valid"); waitActive();
            runOnMainSync(() -> activity.recreate()); waitForIdleSync();
            OmarchyInstallJob.Snapshot accepted = waitTerminal(OmarchyInstallJob.State.READY);
            require(accepted.installedRoot != null && accepted.readPercent == 100, "verified READY state");
            String path = new String(Files.readAllBytes(copyPathAsset(context, files)), StandardCharsets.UTF_8).trim();
            Path root = accepted.installedRoot;
            require(new String(Files.readAllBytes(root.resolve(path)), StandardCharsets.UTF_8).equals("PUBLIC_TOOL"), "PAX UTF8 long path bytes");
            require(Files.isSymbolicLink(root.resolve("usr/bin/tool")), "app UID symlink");
            require(!Files.isSymbolicLink(root.resolve("usr/bin/hard-tool"))
                && new String(Files.readAllBytes(root.resolve("usr/bin/hard-tool")), StandardCharsets.UTF_8).equals("PUBLIC_TOOL"), "hard link copy");
            require(new String(Files.readAllBytes(root.resolve(".loopy-ready")), StandardCharsets.UTF_8)
                .equals(catalog.spec.sha256), "full fixture stream hash marker");
            require(ArchRootfsInstaller.installedVersion(files, catalog.spec).equals(root), "readonly installed version");
            require(cleanStages(files), "no stage after install"); waitWriterClosed();
            checks.add("real JNI PAX install survives Activity recreation");
            Path backup = files.resolve("owned-verified-fixture-backup"); Files.move(root, backup);
            install("bad"); waitTerminal(OmarchyInstallJob.State.FAILED); waitWriterClosed();
            require(!Files.exists(root, LinkOption.NOFOLLOW_LINKS) && cleanStages(files), "bad stream rollback");
            checks.add("corrupt provider stream cannot publish rootfs");
            install("slow"); waitActive();
            runOnMainSync(() -> context.startService(new Intent(context, OmarchyInstallService.class).setAction(OmarchyInstallService.CANCEL)));
            waitTerminal(OmarchyInstallJob.State.CANCELLED); waitWriterClosed();
            require(!Files.exists(root, LinkOption.NOFOLLOW_LINKS) && cleanStages(files), "cancel closes pipe and stage");
            require(new String(Files.readAllBytes(sentinel.resolve("keep")), StandardCharsets.UTF_8).equals("PUBLIC_HOME"), "existing HOME preservation");
            checks.add("cancelled native pipe install preserves existing HOME");
            Files.move(backup, root);
            OmarchyRuntimeCatalog complete = OmarchyRuntimeCatalog.read(context.getAssets().open("full-runtime.properties"));
            final int[] reads = {0}, closes = {0};
            java.io.InputStream noImageRead = new java.io.InputStream() {
                public int read() { reads[0]++; throw new AssertionError("insufficient space read an image"); }
                public void close() { closes[0]++; }
            };
            try {
                ArchRootfsInstaller.install(files, noImageRead, complete.spec);
                throw new AssertionError("full runtime preflight exceeded actual AVD storage");
            } catch (ArchRootfsInstaller.SpaceRequiredException insufficient) {
                require(insufficient.requiredBytes == complete.spec.requiredSpaceBytes()
                    && insufficient.availableBytes < insufficient.requiredBytes, "actual complete image space rejection");
                report.put("complete_image_required_bytes", insufficient.requiredBytes);
                report.put("actual_available_bytes", insufficient.availableBytes);
                report.put("complete_catalog_sha256", complete.spec.sha256);
            }
            require(reads[0] == 0 && closes[0] == 1 && cleanStages(files), "space preflight closes unread source without stage");
            checks.add("complete real catalog low-space preflight runs under app UID");
            runOnMainSync(() -> context.unbindService(binding));
            activity = (OmarchySetupActivity)startActivitySync(new Intent(context, OmarchySetupActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            waitForIdleSync();
            Bitmap screenshot = getUiAutomation().takeScreenshot();
            require(screenshot != null, "native setup screenshot");
            try (FileOutputStream output = new FileOutputStream(files.resolve("setup.png").toFile())) {
                require(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output), "write own screenshot");
            }
            screenshot.recycle();
            report.put("status", "passed"); report.put("checks", new org.json.JSONArray(checks));
        } catch (Throwable failure) {
            try {
                report.put("status", "failed"); report.put("error", failure.toString());
                java.io.StringWriter trace = new java.io.StringWriter(); failure.printStackTrace(new java.io.PrintWriter(trace));
                report.put("fixture_error_stack", trace.toString());
            }
            catch (org.json.JSONException impossible) { }
        }
        try {
            report.put("physical_device", false); report.put("whole_omarchy_runtime", false);
            report.put("full_image", false); report.put("actual_linux_apps", false);
            report.put("documents_ui_grant_flow", false);
            report.put("checks", new org.json.JSONArray(checks));
            Files.write(getTargetContext().getFilesDir().toPath().resolve("setup-report.json"),
                report.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Exception failure) { result.putString("write_error", failure.toString()); }
        result.putString("report", report.toString());
        finish("passed".equals(report.optString("status")) ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
    private Path copyPathAsset(Context context, Path files) throws Exception {
        Path target = files.resolve("long-path.txt");
        try (java.io.InputStream input = context.getAssets().open("long-path.txt")) {
            Files.copy(input, target);
        }
        return target;
    }
    private void install(String kind) throws Exception {
        Context context = getTargetContext();
        Uri uri = Uri.parse("content://" + context.getPackageName() + ".fixture/" + kind);
        long previous = service.snapshot().revision;
        runOnMainSync(() -> context.startForegroundService(new Intent(context, OmarchyInstallService.class)
            .setAction(OmarchyInstallService.INSTALL).setData(uri)));
        long end = android.os.SystemClock.elapsedRealtime() + 10000;
        while (service.snapshot().revision <= previous && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(20);
        require(service.snapshot().revision > previous, "new start command reaches actual install job");
    }
    private void waitActive() throws Exception {
        long end = android.os.SystemClock.elapsedRealtime() + 10000;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (service != null && service.snapshot().active() && service.snapshot().readPercent > 0) return;
            if (service != null && service.snapshot().state == OmarchyInstallJob.State.FAILED)
                throw new AssertionError("install failed before progress: " + service.snapshot().message);
            Thread.sleep(20);
        }
        throw new AssertionError("no real provider read progress");
    }
    private OmarchyInstallJob.Snapshot waitTerminal(OmarchyInstallJob.State expected) throws Exception {
        long end = android.os.SystemClock.elapsedRealtime() + 30000;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            OmarchyInstallJob.Snapshot state = service.snapshot();
            if (!state.active()) {
                require(state.state == expected, "terminal " + state.state + " expected " + expected + " / " + state.message);
                return state;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("terminal state timeout");
    }
    private void waitWriterClosed() throws Exception {
        long end = android.os.SystemClock.elapsedRealtime() + 5000;
        while (OmarchyFixtureProvider.writers.get() != 0 && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(20);
        require(OmarchyFixtureProvider.writers.get() == 0, "provider pipe writer closes");
    }
    private boolean cleanStages(Path files) throws Exception {
        try (java.nio.file.DirectoryStream<Path> children = Files.newDirectoryStream(files, "omarchy-staging-*")) {
            return !children.iterator().hasNext();
        }
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
