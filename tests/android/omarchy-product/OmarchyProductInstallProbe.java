package dev.loopy.desktop;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.provider.DocumentsContract;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Installs into the exact product APK through its real setup Activity/service and DocumentsUI. */
public final class OmarchyProductInstallProbe extends Instrumentation {
    private volatile OmarchySetupActivity activity;
    private volatile OmarchyInstallService service;
    private volatile boolean stopped, resumed;
    private CountDownLatch connected = new CountDownLatch(1);
    private Bundle arguments;
    private final List<String> checks = new ArrayList<>();
    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((OmarchyInstallService.LocalBinder)binder).service(); connected.countDown();
        }
        public void onServiceDisconnected(ComponentName name) { service = null; }
    };
    @Override public void onCreate(Bundle value) { super.onCreate(value); arguments = value; start(); }
    @Override public void callActivityOnCreate(Activity value, Bundle saved) {
        super.callActivityOnCreate(value, saved);
        if (value instanceof OmarchySetupActivity) activity = (OmarchySetupActivity)value;
    }
    @Override public void callActivityOnStop(Activity value) {
        super.callActivityOnStop(value); if (value instanceof OmarchySetupActivity) stopped = true;
    }
    @Override public void callActivityOnResume(Activity value) {
        super.callActivityOnResume(value); if (value instanceof OmarchySetupActivity) resumed = true;
    }
    @Override public void onStart() {
        Context context = getTargetContext(); JSONObject report = new JSONObject(); Bundle result = new Bundle();
        String phase = arguments == null ? "install" : arguments.getString("phase", "install");
        try {
            require("dev.loopy.desktop".equals(context.getPackageName()), "actual product package required");
            report.put("phase", phase).put("app_uid", Process.myUid()).put("pid", Process.myPid());
            report.put("selinux", Files.readString(Path.of("/proc/self/attr/current")).trim());
            require(Process.myUid() >= 10000 && Process.myUid() != 2000, "ordinary Android application UID");
            OmarchyRuntimeCatalog catalog = OmarchyRuntimeCatalog.read(context.getAssets().open("omarchy-runtime.properties"));
            require(catalog.spec.archiveBytes == 2619446405L && catalog.spec.materializedBytes == 8558128286L
                && catalog.spec.entries == 254715 && catalog.packages == 921, "complete original catalog dimensions");
            if ("install".equals(phase)) install(context, catalog, report);
            else if ("commands".equals(phase)) commands(context, catalog, report);
            else throw new AssertionError("Unknown owned phase");
            report.put("status", "passed");
        } catch (Throwable failure) {
            reportPut(report, "status", "failed"); reportPut(report, "error", failure.toString());
            java.io.StringWriter trace = new java.io.StringWriter(); failure.printStackTrace(new java.io.PrintWriter(trace));
            reportPut(report, "trace", trace.toString());
        } finally {
            if (service != null) runOnMainSync(() -> context.unbindService(connection));
        }
        try {
            report.put("checks", new JSONArray(checks)).put("full_image", true)
                .put("physical_device", false).put("hardware_gpu", false).put("whole_omarchy_runtime", false);
            write(context, "full-image-" + phase + "-report.json", report);
        } catch (Exception failure) { result.putString("write_error", failure.toString()); }
        result.putString("report", report.toString());
        finish("passed".equals(report.optString("status")) ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
    private void install(Context context, OmarchyRuntimeCatalog catalog, JSONObject report) throws Exception {
        Path files = context.getFilesDir().toPath();
        require(ArchRootfsInstaller.installedVersion(files, catalog.spec) == null, "fresh complete image destination");
        long available = files.toFile().getUsableSpace();
        report.put("available_before", available).put("required_bytes", catalog.spec.requiredSpaceBytes());
        require(available >= catalog.spec.requiredSpaceBytes(), "actual app-private free space preflight");
        Path home = files.resolve("linux-home"); Files.createDirectory(home);
        Files.writeString(home.resolve("keep-user-profile"), "KEEP_EXISTING_PUBLIC_PROFILE");
        String authority = asset(getContext(), "provider-authority.txt").trim();
        Uri document = DocumentsContract.buildDocumentUri(authority, "image");
        require(context.getContentResolver().getPersistedUriPermissions().isEmpty(), "fresh document permission state");
        try (java.io.InputStream ignored = context.getContentResolver().openInputStream(document)) {
            throw new AssertionError("external document readable before selection");
        } catch (SecurityException | java.io.FileNotFoundException expected) {
            checks.add("real external UID document inaccessible before native selection");
        }
        startActivitySync(new Intent(context, OmarchySetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        runOnMainSync(() -> require(context.bindService(new Intent(context, OmarchyInstallService.class),
            connection, Context.BIND_AUTO_CREATE), "bind actual installation service"));
        require(connected.await(10, TimeUnit.SECONDS), "actual service connected");
        OmarchyInstallService before = service;
        runOnMainSync(() -> {
            Button select = button(activity.getWindow().getDecorView(), "설치 파일 선택");
            stopped = resumed = false;
            require(select != null && select.isEnabled() && select.performClick(), "native setup file button");
        });
        long end = android.os.SystemClock.elapsedRealtime() + 10000;
        while (!stopped && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(20);
        require(stopped, "native setup stopped for DocumentsUI");
        runOnMainSync(() -> { context.unbindService(connection); service = null; });
        String suffix = asset(getContext(), "provider-title-suffix.txt").trim();
        new OmarchyFullPickerDriver(this).select(OmarchyFullDocumentsProvider.TITLE + " " + suffix, () -> resumed);
        require(resumed, "native picker result returned before test rebinding");
        runOnMainSync(() -> {
            connected = new CountDownLatch(1);
            require(context.bindService(new Intent(context, OmarchyInstallService.class), connection,
                Context.BIND_AUTO_CREATE), "rebind actual accepted installation");
        });
        require(connected.await(10, TimeUnit.SECONDS) && service != before, "real service recreated while picker open");
        checks.add("genuine DocumentsUI result and fresh accepting foreground service");
        try (Cursor cursor = context.getContentResolver().query(document, null, null, null, null)) {
            require(cursor != null, "real external provider query");
            int uid = cursor.getExtras().getInt("owner_uid");
            require(uid >= 10000 && uid != Process.myUid(), "separate actual provider UID");
            report.put("provider_uid", uid);
        }
        long started = android.os.SystemClock.elapsedRealtime(); end = started + 7200000;
        while (service.snapshot().active() && android.os.SystemClock.elapsedRealtime() < end) {
            OmarchyInstallJob.Snapshot state = service.snapshot();
            write(context, "full-image-progress.json", new JSONObject().put("state", state.state.name())
                .put("percent", state.readPercent).put("app_uid", Process.myUid()).put("pid", Process.myPid())
                .put("elapsed_ms", android.os.SystemClock.elapsedRealtime() - started));
            Thread.sleep(1000);
        }
        OmarchyInstallJob.Snapshot state = service.snapshot();
        report.put("terminal_state", state.state.name()).put("message", state.message)
            .put("elapsed_ms", android.os.SystemClock.elapsedRealtime() - started);
        require(state.state == OmarchyInstallJob.State.READY, "complete native image installation READY: " + state.message);
        Path root = ArchRootfsInstaller.installedVersion(files, catalog.spec);
        require(root != null && root.equals(state.installedRoot), "committed root exactly matches trusted full-image marker");
        require(Files.readString(home.resolve("keep-user-profile")).equals("KEEP_EXISTING_PUBLIC_PROFILE"),
            "existing public HOME preserved through actual complete extraction");
        require(context.getContentResolver().getPersistedUriPermissions().isEmpty(), "installation-owned persistent read grant released");
        require(context.getSharedPreferences("omarchy_document_grants", Context.MODE_PRIVATE).getAll().isEmpty(),
            "durable grant ownership cleared");
        try (java.nio.file.DirectoryStream<Path> stages = Files.newDirectoryStream(files, "omarchy-staging-*")) {
            require(!stages.iterator().hasNext(), "no incomplete installation stage remains");
        }
        verifyInventory(context, root, report);
        report.put("installed_root", root.toString()).put("available_after", files.toFile().getUsableSpace());
        checks.add("complete native Zstandard/PAX extraction verifies compressed hash, bytes and all catalog counts");
        checks.add("full extraction preserves existing HOME and releases only its own read grant");
    }
    private void verifyInventory(Context context, Path root, JSONObject report) throws Exception {
        java.util.Set<String> expected = new java.util.HashSet<>(List.of(asset(getContext(), "package-names.txt").trim().split("\n")));
        java.util.Set<String> actual = new java.util.HashSet<>();
        try (java.nio.file.DirectoryStream<Path> packages = Files.newDirectoryStream(root.resolve("var/lib/pacman/local"))) {
            for (Path entry : packages) if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                List<String> description = Files.readAllLines(entry.resolve("desc"));
                int index = description.indexOf("%NAME%");
                require(index >= 0 && index + 1 < description.size(), "actual package database name");
                require(actual.add(description.get(index + 1)), "actual package database has no duplicate package");
            }
        }
        require(expected.size() == 921 && actual.equals(expected), "all 921 actual installed package records match verified reference inventory");
        JSONObject expectedFiles = new JSONObject(asset(getContext(), "critical-files.json")); JSONArray observed = new JSONArray();
        for (java.util.Iterator<String> names = expectedFiles.keys(); names.hasNext();) {
            String name = names.next(); JSONObject info = expectedFiles.getJSONObject(name); Path file = root.resolve(name);
            require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) == info.getLong("size"),
                "actual critical binary size: " + name);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (java.io.InputStream input = Files.newInputStream(file)) {
                byte[] block = new byte[65536]; int count;
                while ((count = input.read(block)) != -1) digest.update(block, 0, count);
            }
            StringBuilder hash = new StringBuilder();
            for (byte value : digest.digest()) hash.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
            require(hash.toString().equals(info.getString("sha256")), "actual installed critical binary hash: " + name);
            observed.put(name);
        }
        report.put("actual_package_records", actual.size()).put("critical_binary_hashes_verified", observed);
        checks.add("all actual Pacman records and selected installed binaries independently match pinned reference metadata");
    }
    private void commands(Context context, OmarchyRuntimeCatalog catalog, JSONObject report) throws Exception {
        require(ArchRootfsInstaller.installedVersion(context.getFilesDir().toPath(), catalog.spec) != null,
            "actual complete installed Arch root required for command probe");
        java.lang.reflect.Constructor<RuntimeSession> constructor;
        try { constructor = RuntimeSession.class.getConstructor(Context.class, OmarchyRuntimeCatalog.class); }
        catch (NoSuchMethodException absent) { throw new AssertionError("RuntimeSession cannot select the installed Arch profile", absent); }
        JSONArray observed = new JSONArray();
        try (RuntimeSession runtime = constructor.newInstance(context, catalog)) {
            for (List<String> command : List.of(List.of("/usr/bin/zsh", "--version"),
                    List.of("/usr/bin/tmux", "-V"), List.of("/usr/bin/nvim", "--version"),
                    List.of("/usr/bin/uname", "-m"), List.of("/usr/bin/id", "-u"))) {
                RuntimeResult result = runtime.run(command, 30000);
                observed.put(new JSONObject().put("command", new JSONArray(command)).put("exit_code", result.exitCode)
                    .put("stdout", result.stdout).put("stderr", result.stderr).put("timed_out", result.timedOut));
                report.put("commands", observed);
                require(result.exitCode == 0 && !result.timedOut && !result.truncated, "actual Arch command succeeds: " + command);
                if (command.get(0).endsWith("/id")) require(result.stdout.trim().equals(Integer.toString(Process.myUid())),
                    "actual guest keeps ordinary kernel app UID");
            }
        }
        require(Files.readString(context.getFilesDir().toPath().resolve("linux-home/keep-user-profile"))
            .equals("KEEP_EXISTING_PUBLIC_PROFILE"), "existing HOME preserved across actual Arch sessions");
        checks.add("actual Arch zsh, tmux and Neovim run through production PRoot session at ordinary application UID");
    }
    private static String asset(Context context, String name) throws Exception {
        try (java.io.InputStream input = context.getAssets().open(name)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    private static void write(Context context, String name, JSONObject value) throws Exception {
        Files.writeString(context.getFilesDir().toPath().resolve(name), value.toString(2));
    }
    private static Button button(View view, String text) {
        if (view instanceof Button && text.contentEquals(((Button)view).getText())) return (Button)view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup)view).getChildCount(); i++) {
            Button found = button(((ViewGroup)view).getChildAt(i), text); if (found != null) return found;
        }
        return null;
    }
    private static void reportPut(JSONObject report, String key, Object value) {
        try { report.put(key, value); } catch (org.json.JSONException impossible) { throw new AssertionError(impossible); }
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
