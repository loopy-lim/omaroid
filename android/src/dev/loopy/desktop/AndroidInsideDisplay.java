package dev.loopy.desktop;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.SystemClock;
import android.view.Display;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.List;
import dev.loopy.desktop.AndroidInsideProtocol.*;

/** One shell-owned private display. Never adopts, moves, captures or removes a default-display task. */
final class AndroidInsideDisplay {
    private static final java.util.Set<String> FIXED_CODES = new java.util.HashSet<>(java.util.Arrays.asList(
        "inside-arguments", "inside-button-state", "inside-close-frame-timeout", "inside-connection-stopped",
        "inside-default-display-denied", "inside-display-create", "inside-display-identity", "inside-display-not-empty",
        "inside-display-owner", "inside-flag-unavailable", "inside-focus-timeout", "inside-foreign-task",
        "inside-focus-scope", "inside-focus-shape", "inside-focus-foreign-window", "inside-focus-ambiguous",
        "inside-focus-window-token", "inside-focus-window-owner", "inside-focus-window-type", "inside-focus-window-flags",
        "inside-focus-shell", "inside-focus-api", "inside-focus-service", "inside-focus-method",
        "inside-focus-lifecycle", "inside-focus-cleanup", "inside-focus-service-info",
        "inside-focus-missing-display", "inside-focus-empty-list", "inside-focus-own-window-absent",
        "inside-focus-own-window-unfocused", "inside-focus-observation-changed",
        "inside-focus-result-scope-changed", "inside-focus-result-unavailable",
        "inside-task-unclaimed", "inside-display-cleanup-unconfirmed",
        "inside-foreign-top", "inside-frame-release", "inside-frame-release-timeout", "inside-frame-resized",
        "inside-grant-fd", "inside-grant-shape", "inside-grant-token", "inside-host-package",
        "inside-image-layout", "inside-image-stride", "inside-input-cleanup-pending", "inside-input-focus",
        "inside-input-focus-changed", "inside-input-rejected", "inside-input-retirement-unconfirmed", "inside-input-target",
        "inside-key-repeat-limit", "inside-key-state", "inside-launch-rejected", "inside-launch-timeout",
        "inside-open-timeout", "inside-owned-fd", "inside-packet-size", "inside-packet-timeout",
        "inside-peer-birth-changed", "inside-peer-credentials", "inside-peer-eof", "inside-peer-not-live",
        "inside-peer-pid", "inside-peer-proc-size", "inside-peer-replaced", "inside-peer-socket",
        "inside-peer-stat-pid", "inside-peer-stat-size", "inside-peer-status-fields", "inside-peer-status-pid",
        "inside-peer-status-size", "inside-peer-status-uid", "inside-provider-method", "inside-provider-missing",
        "inside-provider-unavailable", "inside-remove-rejected", "inside-remove-timeout", "inside-resize-epoch",
        "inside-send-eof", "inside-send-timeout", "inside-shell-attribution", "inside-shell-birth",
        "inside-socket-error", "inside-target-component", "inside-target-identity", "inside-target-launcher",
        "inside-target-permission", "inside-target-user", "inside-task-gone", "inside-task-identity",
        "inside-task-unavailable", "inside-window-already-open"));
    /** Carries a constructor-validated constant, never a platform exception message. */
    static final class FixedFailure extends Exception {
        final String code;
        FixedFailure(String code) {
            super(allowed(code)); this.code = code;
        }
        private static String allowed(String code) {
            if (!FIXED_CODES.contains(code)) throw new IllegalArgumentException("inside-unlisted-code");
            return code;
        }
    }
    interface PeerGuard { void check() throws Exception; }
    static final class Pixels {
        final Geometry geometry; final byte[] bytes;
        Pixels(Geometry geometry, byte[] bytes) { this.geometry = geometry; this.bytes = bytes; }
    }
    final Stamp stamp;
    final Target target;
    private final Context context;
    private final int appUid;
    private final AndroidInsideFocus focus;
    private final AndroidInsideFocus.WindowFocus windowFocus;
    private final DisplayManager manager;
    private final PeerGuard peer;
    private final AndroidInsideTargetGuard.SharedTasks shared;
    private final Object tasks;
    private final Method getTasks, removeTask, setFocusedTask, start;
    private final String name;
    private final int requiredFlags, creationFlags;
    private AndroidInsideTargetGuard.Ticket ticket;
    private VirtualDisplay virtual;
    private ImageReader reader;
    private Geometry geometry;
    private int displayId, taskId;
    private boolean released, creationAttempted;

    static Target resolve(Context context, Target requested, int appUid) throws Exception {
        check(requested.uid > 0 && requested.uid != 2000 && requested.uid < 100000 && requested.uid != appUid,
            "inside-target-user");
        ComponentName component = ComponentName.unflattenFromString(requested.component);
        check(component != null, "inside-target-component");
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(component);
        PackageManager pm = context.getPackageManager();
        List<ResolveInfo> rows = pm.queryIntentActivities(launcher, 0);
        check(rows.size() == 1 && rows.get(0).activityInfo != null, "inside-target-launcher");
        ActivityInfo info = rows.get(0).activityInfo;
        check(component.equals(new ComponentName(info.packageName, info.name))
            && info.exported && info.enabled && info.applicationInfo != null && info.applicationInfo.enabled
            && info.applicationInfo.uid == requested.uid, "inside-target-identity");
        check(pm.getApplicationInfo("dev.loopy.desktop", 0).uid == appUid, "inside-host-package");
        if (info.permission != null) check(pm.checkPermission(info.permission,
            "dev.loopy.desktop") == PackageManager.PERMISSION_GRANTED,
            "inside-target-permission");
        return new Target(component.flattenToString(), info.applicationInfo.uid);
    }

    AndroidInsideDisplay(Context context, Stamp stamp, Target target, Geometry geometry,
            PeerGuard peer, AndroidInsideFocus focus, AndroidInsideFocus.WindowFocus windowFocus, int appUid) throws Exception {
        this(context, stamp, target, geometry, peer, focus, windowFocus, appUid, AndroidInsideTargetGuard.NONE);
    }
    AndroidInsideDisplay(Context context, Stamp stamp, Target target, Geometry geometry,
            PeerGuard peer, AndroidInsideFocus focus, AndroidInsideFocus.WindowFocus windowFocus, int appUid,
            AndroidInsideTargetGuard.SharedTasks shared) throws Exception {
        this.context = context; this.stamp = stamp; this.target = target; this.geometry = geometry;
        this.focus = focus; this.windowFocus = windowFocus; this.appUid = appUid;
        this.peer = peer; this.shared = shared; name = "loopy-inside-" + stamp.session + "-" + stamp.window;
        manager = context.getSystemService(DisplayManager.class);
        Class<?> iface = Class.forName("android.app.IActivityTaskManager");
        tasks = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        getTasks = iface.getMethod("getTasks", int.class, boolean.class, boolean.class, int.class);
        removeTask = iface.getMethod("removeTask", int.class);
        setFocusedTask = iface.getMethod("setFocusedTask", int.class);
        start = iface.getMethod("startActivityAsUser", Class.forName("android.app.IApplicationThread"),
            String.class, String.class, Intent.class, String.class, android.os.IBinder.class,
            String.class, int.class, int.class, Class.forName("android.app.ProfilerInfo"),
            android.os.Bundle.class, int.class);
        // Actual named constants and returned flags are both required; no integer fallback.
        creationFlags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            | flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH", 1 << 6)
            | flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL", 1 << 8)
            | flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_TRUSTED", 1 << 10)
            | flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_OWN_FOCUS", 1 << 14)
            | flag(DisplayManager.class, "VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED", 1 << 16);
        requiredFlags = Display.FLAG_PRIVATE | flag(Display.class, "FLAG_TRUSTED", 1 << 7)
            | flag(Display.class, "FLAG_OWN_FOCUS", 1 << 11)
            | flag(Display.class, "FLAG_STEAL_TOP_FOCUS_DISABLED", 1 << 12);
        peer.check(); ticket = AndroidInsideTargetGuard.admit(descriptor(), snapshot(), shared);
    }
    /** The caller owns this object before Android can create resources that need retirement. */
    void create() throws Exception {
        peer.check(); check(virtual == null && !creationAttempted && !released, "inside-display-create");
        reader = newReader(geometry);
        creationAttempted = true;
        virtual = manager.createVirtualDisplay(name, geometry.width, geometry.height,
            geometry.density, reader.getSurface(), creationFlags);
        check(virtual != null && virtual.getDisplay() != null, "inside-display-create");
        displayId = virtual.getDisplay().getDisplayId(); guardDisplay();
        focus.watch(displayId, target.uid, geometry);
    }
    Geometry geometry() { return geometry; }
    int displayId() { return displayId; }
    int taskId() { return taskId; }
    TaskLease lease() { return new TaskLease(stamp, target, taskId, displayId); }

    TaskObservation launch() throws Exception {
        return launch(null);
    }
    TaskObservation launch(String initialUrl) throws Exception {
        peer.check(); shared.check(); guardDisplay(); check(rows().isEmpty(), "inside-display-not-empty");
        Intent intent = AndroidInsideLaunchIntent.create(target, initialUrl);
        AndroidInsideTargetGuard.Snapshot currentSnapshot = snapshot();
        ticket = ticket.recheck(descriptor(), currentSnapshot);
        shared.check();
        int result = (Integer) start.invoke(tasks, null, "com.android.shell", null, intent,
            null, null, null, 0, 0, null,
            ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle(), 0);
        ticket.started(result);
        long end = SystemClock.elapsedRealtime() + 8000;
        while (true) {
            peer.check(); Object row = ownRow(true, true);
            if (row != null) {
                ActivityInfo top = (ActivityInfo) field(row, "topActivityInfo");
                ComponentName base = (ComponentName) field(row, "baseActivity");
                ComponentName current = (ComponentName) field(row, "topActivity");
                String packageName = ComponentName.unflattenFromString(target.component).getPackageName();
                check(current == null || packageName.equals(current.getPackageName()), "inside-foreign-top");
                check(top == null || top.applicationInfo != null && top.applicationInfo.uid == target.uid
                    && packageName.equals(top.packageName), "inside-foreign-top");
                if (base != null && top != null && current != null
                        && (Boolean) field(row, "isRunning") && (Boolean) field(row, "isVisible"))
                    { TaskObservation actual = observe(); shared.check(); return actual; }
            }
            check(SystemClock.elapsedRealtime() < end, "inside-launch-timeout");
            SystemClock.sleep(20);
        }
    }
    TaskObservation observe() throws Exception { peer.check(); return observeOwned(); }
    boolean sharedTask(AndroidInsideTargetGuard.Descriptor requested, AndroidInsideTargetGuard.TaskRecord actual) throws Exception {
        peer.check(); guardDisplay();
        if (!ticket.mayShare(requested, actual) || taskId <= 0
            || actual.taskId != taskId || actual.displayId != displayId) return false;
        AndroidInsideTargetGuard.TaskRecord live = record(ownRow(false, false));
        boolean permitted = ticket.mayShare(requested, live)
            && live.taskId == taskId && live.displayId == displayId;
        peer.check(); guardDisplay(); return permitted;
    }
    /** Peer death cannot veto cleanup of this object's immutable display/task lease. */
    TaskObservation observeOwned() throws Exception {
        observeTaskOwned(); boolean windowFocused = focus.focused(displayId, taskId, target.uid, geometry, windowFocus);
        TaskObservation after = observeTaskOwned();
        return new TaskObservation(after.task, after.topUid, after.visible, after.running, windowFocused);
    }
    private TaskObservation observeTaskOwned() throws Exception {
        guardDisplay(); Object row = ownRow(false, false);
        ActivityInfo top = (ActivityInfo) field(row, "topActivityInfo");
        ComponentName current = (ComponentName) field(row, "topActivity");
        check(top != null && current != null && sameTop(top, current), "inside-foreign-top");
        boolean running = (Boolean) field(row, "isRunning"), visible = (Boolean) field(row, "isVisible");
        check(running && visible, "inside-task-unavailable");
        // Raw task metadata brackets the independent per-display window-focus witness.
        return new TaskObservation(lease(), top.applicationInfo.uid, visible, running,
            (Boolean) field(row, "isFocused"));
    }
    TaskObservation focus() throws Exception {
        TaskObservation before = observe();
        if (!before.focused) setFocusedTask.invoke(tasks, taskId);
        long end = SystemClock.elapsedRealtime() + 1000;
        while (true) {
            TaskObservation actual = observe(); if (actual.focused) return actual;
            check(SystemClock.elapsedRealtime() < end, focus.timeoutCode(displayId, taskId)); SystemClock.sleep(10);
        }
    }
    void resize(Geometry next) throws Exception {
        observe(); check(next.epoch == geometry.epoch + 1, "inside-resize-epoch");
        ImageReader replacement = newReader(next), previous = reader;
        try {
            focus.watch(displayId, target.uid, next);
            virtual.resize(next.width, next.height, next.density);
            virtual.setSurface(replacement.getSurface());
            reader = replacement; geometry = next;
        } catch (Exception failure) { replacement.close(); throw failure; }
        finally { if (reader == replacement) previous.close(); }
        observe();
    }
    /** Copy only this reader's newest image. No queue, file, pixel log or other-display readback. */
    Pixels pixels(boolean copy) throws Exception {
        observe(); if (!copy) return null;
        Image image = reader.acquireLatestImage(); if (image == null) return null;
        try {
            check(image.getWidth() == geometry.width && image.getHeight() == geometry.height
                && image.getPlanes().length == 1, "inside-image-layout");
            Image.Plane plane = image.getPlanes()[0]; ByteBuffer source = plane.getBuffer();
            int stride = plane.getRowStride(), width = geometry.width * 4;
            long bytes = (long) width * geometry.height;
            check(plane.getPixelStride() == 4 && stride >= width && stride <= width + 4096
                && bytes <= AndroidInsideProtocol.MAX_FRAME_BYTES
                && source.limit() >= (long) (geometry.height - 1) * stride + width, "inside-image-stride");
            byte[] tight = new byte[(int) bytes];
            for (int y = 0; y < geometry.height; y++) {
                ByteBuffer row = source.duplicate(); row.position(y * stride);
                row.get(tight, y * width, width);
            }
            observe(); return new Pixels(geometry, tight);
        } finally { image.close(); }
    }
    /** Base ownership remains required for removal even if a foreign top activity blocked inputs/capture. */
    boolean removeOwnedTask() throws Exception {
        if (released) return taskId == 0;
        if (virtual == null) return taskId == 0;
        Object row = ownRow(true, false); if (row == null) return true;
        check(ticket.mayRemove(record(row)), "inside-task-unclaimed");
        check(taskId > 0 && (Boolean) removeTask.invoke(tasks, taskId), "inside-remove-rejected");
        long end = SystemClock.elapsedRealtime() + 2000;
        while (!rows().isEmpty()) {
            ownRow(false, false); check(SystemClock.elapsedRealtime() < end, "inside-remove-timeout");
            SystemClock.sleep(20);
        }
        return true;
    }
    boolean releaseDisplay() throws Exception {
        if (!released) {
            if (virtual == null) {
                if (reader != null) reader.close();
                check(!creationAttempted, "inside-display-cleanup-unconfirmed"); released = true; return true;
            }
            guardDisplay(); check(ticket.mayReleaseDisplay(displayId, records(rows())), "inside-task-unclaimed");
            virtual.release(); released = true; reader.close();
        }
        long end = SystemClock.elapsedRealtime() + 2000;
        while (manager.getDisplay(displayId) != null && SystemClock.elapsedRealtime() < end) SystemClock.sleep(20);
        boolean removed = manager.getDisplay(displayId) == null;
        if (removed) focus.forget(displayId);
        return removed;
    }
    private boolean sameTop(ActivityInfo top, ComponentName component) {
        return top.applicationInfo != null && top.applicationInfo.uid == target.uid && component != null
            && ComponentName.unflattenFromString(target.component).getPackageName().equals(component.getPackageName())
            && component.getPackageName().equals(top.packageName);
    }
    private Object ownRow(boolean emptyAllowed, boolean mayClaim) throws Exception {
        guardDisplay(); List<?> rows = rows();
        if (rows.isEmpty()) { check(emptyAllowed, "inside-task-gone"); return null; }
        Object row = rows.get(0); int id = (Integer) field(row, "taskId");
        Intent baseIntent = (Intent) field(row, "baseIntent");
        ComponentName base = (ComponentName) field(row, "baseActivity");
        if (taskId == 0) {
            check(mayClaim, "inside-task-unclaimed"); taskId = ticket.claim(displayId, records(rows));
        }
        check(id > 0 && taskId == id
            && (Integer) field(row, "displayId") == displayId
            && (Integer) field(row, "effectiveUid") == target.uid
            && baseIntent != null && ComponentName.unflattenFromString(target.component).equals(baseIntent.getComponent())
            && (base == null || ComponentName.unflattenFromString(target.component).getPackageName()
                .equals(base.getPackageName())), "inside-task-identity");
        check(ticket.mayRemove(record(row)), "inside-task-identity");
        return row;
    }
    private AndroidInsideTargetGuard.Descriptor descriptor() throws Exception {
        Target current = resolve(context, target, appUid);
        ActivityInfo info = context.getPackageManager().getActivityInfo(
            ComponentName.unflattenFromString(current.component), 0);
        PackageManager pm = context.getPackageManager();
        if (info.permission != null) check(pm.checkPermission(info.permission,
            "dev.loopy.desktop") == PackageManager.PERMISSION_GRANTED, "inside-target-permission");
        AndroidInsideTargetGuard.Activity launcher = activityMetadata(info);
        ActivityInfo actual = info.targetActivity == null ? info : pm.getActivityInfo(
            new ComponentName(info.packageName, info.targetActivity), 0);
        return new AndroidInsideTargetGuard.Descriptor(launcher, activityMetadata(actual));
    }
    private static AndroidInsideTargetGuard.Activity activityMetadata(ActivityInfo info) throws Exception {
        check(info != null && info.applicationInfo != null && info.applicationInfo.sourceDir != null
            && !info.applicationInfo.sourceDir.isEmpty(), "inside-target-identity");
        return new AndroidInsideTargetGuard.Activity(new ComponentName(info.packageName, info.name).flattenToString(),
            info.applicationInfo.packageName, info.applicationInfo.sourceDir, info.applicationInfo.uid,
            info.launchMode, info.documentLaunchMode, info.targetActivity, info.flags, info.exported,
            info.enabled, info.applicationInfo.enabled, info.permission);
    }
    private AndroidInsideTargetGuard.Snapshot snapshot() throws Exception {
        boolean allowed = context.checkPermission("android.permission.REAL_GET_TASKS", android.os.Process.myPid(), 2000)
            == PackageManager.PERMISSION_GRANTED && context.checkPermission("android.permission.MANAGE_ACTIVITY_TASKS",
                android.os.Process.myPid(), 2000) == PackageManager.PERMISSION_GRANTED;
        check(allowed, "inside-target-permission");
        Object value = getTasks.invoke(tasks, AndroidInsideTargetGuard.QUERY_LIMIT, false, false, -1);
        check(value instanceof List && ((List<?>) value).size() < AndroidInsideTargetGuard.QUERY_LIMIT,
            "inside-task-unavailable");
        return new AndroidInsideTargetGuard.Snapshot(true, AndroidInsideTargetGuard.QUERY_LIMIT, records((List<?>) value));
    }
    private static AndroidInsideTargetGuard.TaskRecord record(Object row) throws Exception {
        Intent base = (Intent) field(row, "baseIntent"); ComponentName top = (ComponentName) field(row, "topActivity");
        ComponentName real = (ComponentName) field(row, "realActivity"), original = (ComponentName) field(row, "origActivity");
        return new AndroidInsideTargetGuard.TaskRecord((Integer) field(row, "taskId"),
            (Integer) field(row, "displayId"), (Integer) field(row, "effectiveUid"),
            base == null || base.getComponent() == null ? null : base.getComponent().flattenToString(),
            top == null ? null : top.flattenToString(), real == null ? null : real.flattenToString(),
            original == null ? null : original.flattenToString());
    }
    private static List<AndroidInsideTargetGuard.TaskRecord> records(List<?> rows) throws Exception {
        List<AndroidInsideTargetGuard.TaskRecord> result = new java.util.ArrayList<>();
        for (Object row : rows) result.add(record(row)); return result;
    }
    private List<?> rows() throws Exception {
        check(displayId > 0, "inside-default-display-denied");
        Object value = getTasks.invoke(tasks, 2, false, false, displayId);
        check(value instanceof List && ((List<?>) value).size() <= 1, "inside-foreign-task");
        return (List<?>) value;
    }
    private void guardDisplay() throws Exception {
        check(displayId > 0 && virtual != null && !released, "inside-display-identity");
        Display value = manager.getDisplay(displayId);
        check(value != null && value.isValid() && name.equals(value.getName())
            && value.getDisplayId() == displayId
            && (Integer) Display.class.getMethod("getOwnerUid").invoke(value) == 2000
            && "com.android.shell".equals(Display.class.getMethod("getOwnerPackageName").invoke(value))
            && (value.getFlags() & requiredFlags) == requiredFlags, "inside-display-owner");
    }
    private static ImageReader newReader(Geometry geometry) {
        return ImageReader.newInstance(geometry.width, geometry.height, PixelFormat.RGBA_8888, 2);
    }
    static Object field(Object row, String name) throws Exception { return row.getClass().getField(name).get(row); }
    static int flag(Class<?> type, String name, int expected) throws Exception {
        int actual = type.getField(name).getInt(null); check(actual == expected, "inside-flag-unavailable"); return actual;
    }
    static void check(boolean allowed, String fixedCode) throws Exception {
        if (!allowed) throw new FixedFailure(fixedCode);
    }
}
