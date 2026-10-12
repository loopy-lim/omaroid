package dev.loopy.desktop;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.provider.DocumentsContract;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Drives real setup button and system DocumentsUI selection across two app UIDs. */
public final class OmarchyDocumentPickerProbe extends Instrumentation {
    private OmarchySetupActivity activity;
    private OmarchyInstallService service;
    private Bundle arguments;
    private CountDownLatch connected = new CountDownLatch(1);
    private volatile boolean setupStopped;
    private volatile boolean setupResumed;
    private String pickerTrace = "";
    private final List<String> checks = new ArrayList<>();
    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((OmarchyInstallService.LocalBinder)binder).service(); connected.countDown();
        }
        public void onServiceDisconnected(ComponentName name) { service = null; }
    };
    @Override public void callActivityOnCreate(Activity value, Bundle saved) {
        super.callActivityOnCreate(value, saved);
        if (value instanceof OmarchySetupActivity) activity = (OmarchySetupActivity)value;
    }
    @Override public void callActivityOnStop(Activity value) {
        super.callActivityOnStop(value);
        if (value instanceof OmarchySetupActivity) setupStopped = true;
    }
    @Override public void callActivityOnResume(Activity value) {
        super.callActivityOnResume(value);
        if (value instanceof OmarchySetupActivity) setupResumed = true;
    }
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); this.arguments = arguments; start(); }
    @Override public void onStart() {
        JSONObject report = new JSONObject(); Bundle result = new Bundle();
        Context context = getTargetContext();
        try {
            android.accessibilityservice.AccessibilityServiceInfo access = getUiAutomation().getServiceInfo();
            access.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                | android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            getUiAutomation().setServiceInfo(access);
            String authority;
            try (java.io.InputStream input = context.getAssets().open("provider-authority.txt")) {
                byte[] bytes = new byte[200]; int count = input.read(bytes);
                authority = new String(bytes, 0, count, StandardCharsets.UTF_8).trim();
            }
            Uri document = DocumentsContract.buildDocumentUri(authority, "image");
            String mode;
            try (java.io.InputStream input = context.getAssets().open("grant-mode.txt")) {
                byte[] bytes = new byte[32]; int count = input.read(bytes);
                mode = new String(bytes, 0, count, StandardCharsets.UTF_8).trim();
            }
            String title = "Omarchy public fixture " + context.getPackageName().substring(context.getPackageName().lastIndexOf('.') + 1);
            boolean interrupted = mode.startsWith("interrupted");
            boolean previousGrant = "existing".equals(mode) || "interrupted-existing".equals(mode);
            boolean recovery = interrupted && arguments != null && "recover".equals(arguments.getString("phase"));
            JSONObject prepared = null;
            if (recovery) {
                prepared = new JSONObject(new String(Files.readAllBytes(context.getFilesDir().toPath()
                    .resolve("interrupted-prepared.json")), StandardCharsets.UTF_8));
                require(prepared.getInt("app_uid") == Process.myUid() && prepared.getInt("pid") != Process.myPid(),
                    "new actual process with unchanged app UID");
                require(granted(document), "killed install persisted read grant remains accessible");
                require(Files.isDirectory(context.getFilesDir().toPath().resolve(prepared.getString("stage"))),
                    "actual killed installation left its stage");
                checks.add("cold app process starts with the actual interrupted stage and persisted read grant");
            } else {
                require(context.getContentResolver().getPersistedUriPermissions().isEmpty(), "fresh app grant state");
                try (java.io.InputStream ignored = context.getContentResolver().openInputStream(document)) {
                    throw new AssertionError("external document readable before user selection");
                } catch (SecurityException | java.io.FileNotFoundException expected) {
                    checks.add("external UID document inaccessible before picker selection");
                }
            }
            if (previousGrant && !recovery) {
                Activity preparatory = startActivitySync(new Intent(context, OmarchyExistingGrantFixture.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
                runOnMainSync(() -> require(button(preparatory.getWindow().getDecorView(), "Keep public read grant").performClick(),
                    "preparatory native choose button"));
                chooseDocument(title);
                long end = android.os.SystemClock.elapsedRealtime() + 10000;
                while (OmarchyExistingGrantFixture.selected == null && OmarchyExistingGrantFixture.error == null
                        && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(20);
                require(document.equals(OmarchyExistingGrantFixture.selected) && granted(document),
                    "real prior user grant retained: " + OmarchyExistingGrantFixture.error);
                checks.add("pre-existing read grant acquired through a separate real system picker callback");
            }
            java.nio.file.Path blocked = null;
            int blockedMode = 0;
            if ("journal-write-failure".equals(mode)) {
                blocked = java.nio.file.Paths.get(context.getApplicationInfo().dataDir, "shared_prefs");
                Files.createDirectories(blocked);
                blockedMode = android.system.Os.stat(blocked.toString()).st_mode & 0777;
                android.system.Os.chmod(blocked.toString(), blockedMode & ~0222);
                require((android.system.Os.stat(blocked.toString()).st_mode & 0222) == 0, "actual private directory is not writable");
            }
            activity = (OmarchySetupActivity)startActivitySync(new Intent(context, OmarchySetupActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            runOnMainSync(() -> require(context.bindService(new Intent(context, OmarchyInstallService.class),
                connection, Context.BIND_AUTO_CREATE), "private service binding"));
            require(connected.await(10, TimeUnit.SECONDS), "service connected"); waitForIdleSync();
            if (recovery) {
                require(granted(document) == previousGrant, previousGrant
                    ? "cold service must preserve the prior user grant"
                    : "cold service must release only the killed install's owned read grant");
                checks.add(previousGrant ? "cold service preserves the real prior user read grant"
                    : "cold service releases the actual killed install read grant before selecting again");
            }
            pick(context, title);
            if (blocked != null) {
                long failedBy = android.os.SystemClock.elapsedRealtime() + 10000;
                while (service.snapshot().state != OmarchyInstallJob.State.FAILED
                        && android.os.SystemClock.elapsedRealtime() < failedBy) Thread.sleep(20);
                require(service.snapshot().state == OmarchyInstallJob.State.FAILED,
                    "journal write failure reaches native failure state: " + service.snapshot().state);
                require(!granted(document), "no persisted read grant after failed ownership write");
                try (Cursor cursor = context.getContentResolver().query(document, null, null, null, null)) {
                    require(cursor != null && cursor.getExtras().getInt("stream_opens", -1) == 0,
                        "actual external provider stream remains unopened on journal write failure");
                }
                try (java.nio.file.DirectoryStream<java.nio.file.Path> stages = Files.newDirectoryStream(
                        context.getFilesDir().toPath(), "omarchy-staging-*")) {
                    require(!stages.iterator().hasNext(), "failed ownership write starts no staging");
                }
                android.system.Os.chmod(blocked.toString(), blockedMode);
                checks.add("real private journal write failure takes no read grant and opens no stream or staging");
                pick(context, title);
            }
            waitState(true);
            require(granted(document), "Activity retained selected read grant while worker active");
            int owner;
            try (Cursor cursor = context.getContentResolver().query(document, null, null, null, null)) {
                require(cursor != null, "granted external provider query"); owner = cursor.getExtras().getInt("owner_uid", -1);
            }
            require(owner >= 10000 && owner != Process.myUid(), "different actual provider UID");
            report.put("app_uid", Process.myUid()); report.put("provider_uid", owner);
            if (interrupted && !recovery) {
                prepareInterrupted(context, report); return; // The driver kills this live owned process.
            }
            runOnMainSync(() -> activity.recreate()); waitForIdleSync();
            require(granted(document), "rotation retains install grant");
            if ("cancelled".equals(mode)) runOnMainSync(() -> {
                Button cancel = button(activity.getWindow().getDecorView(), "설치 취소");
                require(cancel != null && cancel.isEnabled() && cancel.performClick(), "actual native cancel button");
            });
            waitState(false);
            require(service.snapshot().state == ("cancelled".equals(mode) ? OmarchyInstallJob.State.CANCELLED
                : OmarchyInstallJob.State.READY), "expected native install terminal state");
            if (previousGrant) require(granted(document), "previous persisted grant preserved");
            else {
                long end = android.os.SystemClock.elapsedRealtime() + 5000;
                while (granted(document) && android.os.SystemClock.elapsedRealtime() < end) Thread.sleep(20);
                require(!granted(document), "service releases only newly acquired persistable read grant");
            }
            if (!"cancelled".equals(mode)) require(service.snapshot().installedRoot != null
                && Files.isRegularFile(service.snapshot().installedRoot.resolve(".loopy-ready")), "actual committed rootfs");
            else try (java.nio.file.DirectoryStream<java.nio.file.Path> stages = Files.newDirectoryStream(
                    context.getFilesDir().toPath(), "omarchy-staging-*")) {
                require(!stages.iterator().hasNext(), "cancel removes actual owned staging");
            }
            if (recovery) {
                java.nio.file.Path files = context.getFilesDir().toPath();
                require(!Files.exists(files.resolve(prepared.getString("stage"))), "retry removes killed install stage");
                require("KEEP_PUBLIC_HOME".equals(new String(Files.readAllBytes(files.resolve("public-recovery-home/keep")),
                    StandardCharsets.UTF_8)), "orphan symlink cleanup preserves public HOME");
                require("KEEP_PUBLIC_VERSION".equals(new String(Files.readAllBytes(files.resolve(
                    "omarchy-rootfs-" + "0".repeat(64) + "/keep")), StandardCharsets.UTF_8)), "older version preserved");
                checks.add("actual cold retry removes only killed staging and preserves HOME, link targets and old version");
                report.put("interrupted_grant_cleanup_implemented", true);
                report.put("prior_pid", prepared.getInt("pid")); report.put("pid", Process.myPid());
            }
            checks.add("real external DocumentsUI selection reaches production Activity/service/JNI " + mode);
            checks.add("read grant survives rotation; new grants released and previous user grants preserved");
            report.put("mode", mode);
            report.put("status", "passed");
        } catch (Throwable failure) {
            try {
                report.put("status", "failed"); report.put("error", failure.toString());
                report.put("picker_trace", pickerTrace);
                report.put("visible_owned_vm_nodes", labels(ownedRoot(), new ArrayList<>()));
            } catch (Exception ignored) { }
        }
        try {
            report.put("checks", new org.json.JSONArray(checks)); report.put("physical_device", false);
            report.put("whole_omarchy_runtime", false); report.put("full_image", false);
            Files.write(context.getFilesDir().toPath().resolve("document-picker-report.json"), report.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Exception failed) { result.putString("write_error", failed.toString()); }
        result.putString("report", report.toString());
        finish("passed".equals(report.optString("status")) ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
    private void pick(Context context, String title) throws Exception {
        runOnMainSync(() -> {
            Button select = button(activity.getWindow().getDecorView(), "설치 파일 선택");
            setupStopped = false; setupResumed = false;
            require(select != null && select.isEnabled() && select.performClick(), "actual native choose button");
        });
        long stoppedBy = android.os.SystemClock.elapsedRealtime() + 10000;
        while (!setupStopped && android.os.SystemClock.elapsedRealtime() < stoppedBy) Thread.sleep(20);
        require(setupStopped, "actual setup onStop after opening DocumentsUI");
        OmarchyInstallService beforePicker = service;
        runOnMainSync(() -> { context.unbindService(connection); service = null; });
        waitForIdleSync();
        chooseDocument(title);
        long returnedBy = android.os.SystemClock.elapsedRealtime() + 10000;
        while (!setupResumed && android.os.SystemClock.elapsedRealtime() < returnedBy) Thread.sleep(20);
        require(setupResumed, "native Activity result/resume completes before adding test binding");
        runOnMainSync(() -> {
            connected = new CountDownLatch(1);
            require(context.bindService(new Intent(context, OmarchyInstallService.class), connection, Context.BIND_AUTO_CREATE),
                "rebind after real document result");
        });
        require(connected.await(10, TimeUnit.SECONDS), "service reconnected after picker");
        require(service != beforePicker, "real service recreation during native picker absence");
        checks.add("picker onStop releases both UI/test bindings and actual service is recreated");
    }
    private void prepareInterrupted(Context context, JSONObject report) throws Exception {
        java.nio.file.Path files = context.getFilesDir().toPath(), stage;
        try (java.nio.file.DirectoryStream<java.nio.file.Path> stages = Files.newDirectoryStream(files, "omarchy-staging-*")) {
            java.util.Iterator<java.nio.file.Path> iterator = stages.iterator();
            require(iterator.hasNext(), "actual production installer stage exists"); stage = iterator.next();
            require(!iterator.hasNext() && service.snapshot().active(), "one actual install still active");
        }
        java.nio.file.Path home = files.resolve("public-recovery-home"); Files.createDirectory(home);
        Files.write(home.resolve("keep"), "KEEP_PUBLIC_HOME".getBytes(StandardCharsets.UTF_8));
        java.nio.file.Path old = files.resolve("omarchy-rootfs-" + "0".repeat(64)); Files.createDirectory(old);
        Files.write(old.resolve("keep"), "KEEP_PUBLIC_VERSION".getBytes(StandardCharsets.UTF_8));
        Files.createSymbolicLink(stage.resolve("home-link"), home);
        report.put("status", "prepared"); report.put("pid", Process.myPid());
        report.put("stage", stage.getFileName().toString()); report.put("active", service.snapshot().active());
        report.put("checks", new org.json.JSONArray(checks));
        Files.write(files.resolve("interrupted-prepared.json"), report.toString(2).getBytes(StandardCharsets.UTF_8));
    }
    private void chooseDocument(String title) throws Exception {
        long end = android.os.SystemClock.elapsedRealtime() + 10000;
        boolean selected = false;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (clickRoot(title)) { selected = true; break; }
            AccessibilityNodeInfo root = ownedRoot();
            if (visibleLabel(root, "Open from")) scrollRoots(root);
            else clickLabel("Show roots");
            Thread.sleep(100);
        }
        require(selected, "actual DocumentsUI provider root row selection");
        end = android.os.SystemClock.elapsedRealtime() + 10000;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (activity == null ? OmarchyExistingGrantFixture.selected != null : setupResumed) return;
            AccessibilityNodeInfo root = ownedRoot();
            pickerTrace = "drawer=" + visibleLabel(root, "Open from") + ", title=" + visibleLabel(root, title)
                + ", file=" + visibleLabel(root, "Public installer test.tar.zst");
            if (!visibleLabel(root, "Open from") && visibleLabel(root, title)
                    && activateFile(root)) Thread.sleep(300);
            else Thread.sleep(100);
        }
        throw new AssertionError("actual DocumentsUI result after drawer closes and file activation");
    }
    private boolean activateFile(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo item = fileItem(root);
        pickerTrace += ", file-item=" + (item != null);
        if (item != null) {
            if (!item.isFocused() && !item.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return false;
            long now = android.os.SystemClock.uptimeMillis();
            boolean pressed = getUiAutomation().injectInputEvent(new android.view.KeyEvent(now, now,
                android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0, 0, -1, 0, 0,
                android.view.InputDevice.SOURCE_KEYBOARD), true);
            boolean released = getUiAutomation().injectInputEvent(new android.view.KeyEvent(now, now + 20,
                android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER, 0, 0, -1, 0, 0,
                android.view.InputDevice.SOURCE_KEYBOARD), true);
            pickerTrace += ", focused-item-enter=" + pressed + "/" + released;
            return pressed && released;
        }
        return false;
    }
    private AccessibilityNodeInfo fileItem(AccessibilityNodeInfo node) {
        if (node == null) return null;
        String id = node.getViewIdResourceName();
        if (id != null && id.endsWith(":id/item_root") && node.isVisibleToUser() && node.isEnabled()
                && hasText(node, "Public installer test.tar.zst")) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = fileItem(node.getChild(i)); if (found != null) return found;
        }
        return null;
    }
    private boolean hasText(AccessibilityNodeInfo node, String label) {
        if (node == null) return false;
        if (label.contentEquals(node.getText() == null ? "" : node.getText())) return true;
        for (int i = 0; i < node.getChildCount(); i++) if (hasText(node.getChild(i), label)) return true;
        return false;
    }
    private AccessibilityNodeInfo ownedRoot() {
        getUiAutomation().clearCache(); // Reopening the same picker must not reuse hidden nodes.
        return getUiAutomation().getRootInActiveWindow();
    }
    private boolean clickRoot(String title) {
        AccessibilityNodeInfo root = ownedRoot();
        if (root == null) return false;
        for (AccessibilityNodeInfo text : root.findAccessibilityNodeInfosByText(title)) {
            if (!title.contentEquals(text.getText() == null ? "" : text.getText())) continue;
            for (AccessibilityNodeInfo node = text; node != null; node = node.getParent()) {
                // Public fixture roots advertise 0 bytes. The toolbar title has no such child.
                if (node.isVisibleToUser() && node.isEnabled() && node.isClickable()
                        && visibleLabel(node, "0 B free") && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
        }
        return false;
    }
    private boolean scrollRoots(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isVisibleToUser() && node.isScrollable()
                && !node.findAccessibilityNodeInfosByText("Omarchy public fixture").isEmpty()
                && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true;
        for (int i = 0; i < node.getChildCount(); i++) if (scrollRoots(node.getChild(i))) return true;
        return false;
    }
    private boolean visibleLabel(AccessibilityNodeInfo root, String label) {
        return findVisibleLabel(root, label) != null;
    }
    private AccessibilityNodeInfo findVisibleLabel(AccessibilityNodeInfo node, String label) {
        if (node == null) return null;
        if (node.isVisibleToUser() && (label.contentEquals(node.getText() == null ? "" : node.getText())
                || label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription()))) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = findVisibleLabel(node.getChild(i), label);
            if (found != null) return found;
        }
        return null;
    }
    private void waitState(boolean active) throws Exception {
        long end = android.os.SystemClock.elapsedRealtime() + 15000;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (service.snapshot().active() == active && (!active || service.snapshot().readPercent > 0)) return;
            Thread.sleep(20);
        }
        throw new AssertionError("install state timed out: " + service.snapshot().state + " / " + service.snapshot().message);
    }
    private boolean granted(Uri uri) {
        for (UriPermission permission : getTargetContext().getContentResolver().getPersistedUriPermissions())
            if (permission.isReadPermission() && permission.getUri().equals(uri)) return true;
        return false;
    }
    private Button button(View view, String text) {
        if (view instanceof Button && text.contentEquals(((Button)view).getText())) return (Button)view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup)view).getChildCount(); i++) {
            Button found = button(((ViewGroup)view).getChildAt(i), text); if (found != null) return found;
        }
        return null;
    }
    private boolean clickLabel(String label) {
        AccessibilityNodeInfo root = ownedRoot();
        if (root == null) return false;
        for (AccessibilityNodeInfo found : root.findAccessibilityNodeInfosByText(label)) {
            if (!label.contentEquals(found.getText() == null ? "" : found.getText())
                    && !label.contentEquals(found.getContentDescription() == null ? "" : found.getContentDescription())) continue;
            AccessibilityNodeInfo node = found;
            for (int i = 0; node != null && i < 8; i++, node = node.getParent())
                if (node.isVisibleToUser() && node.isEnabled() && node.isClickable()
                        && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        }
        return clickDescription(root, label);
    }
    private boolean clickDescription(AccessibilityNodeInfo node, String label) {
        if (label.contentEquals(node.getContentDescription() == null ? "" : node.getContentDescription())
                && node.isVisibleToUser() && node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i); if (child != null && clickDescription(child, label)) return true;
        }
        return false;
    }
    private String labels(AccessibilityNodeInfo node, List<String> found) {
        if (node == null || found.size() >= 60) return found.toString();
        if (node.getText() != null) found.add(node.getText().toString());
        if (node.getContentDescription() != null) found.add(node.getContentDescription().toString());
        for (int i = 0; i < node.getChildCount(); i++) labels(node.getChild(i), found);
        return found.toString();
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
