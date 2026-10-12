package dev.loopy.desktop;

import android.app.ActivityManager;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Android's actual task stack must keep a catalog launch out of the desktop task. */
final class AndroidAppTaskTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    AndroidAppTaskTests(Instrumentation runner) { this.runner = runner; }

    void androidCatalogLaunchKeepsDesktopTaskIndependent() throws Exception {
        PackageManager packages = runner.getTargetContext().getPackageManager();
        String owner = runner.getTargetContext().getPackageName();
        Intent returnHome = packages.getLaunchIntentForPackage(owner);
        require(returnHome != null && returnHome.getComponent() != null
            && MainActivity.class.getName().equals(returnHome.getComponent().getClassName()),
            "public package launch intent does not return to MainActivity");
        Intent settings = packages.getLaunchIntentForPackage("com.android.settings");
        require(settings != null && settings.getComponent() != null,
            "installed Settings launcher fixture is unavailable");
        ActivityInfo fixture = packages.getActivityInfo(settings.getComponent(), 0);
        evidence.put("settings_component", settings.getComponent().flattenToString());
        evidence.put("settings_launch_mode", fixture.launchMode);
        require(fixture.exported && fixture.enabled && fixture.launchMode == ActivityInfo.LAUNCH_MULTIPLE,
            "Settings fixture must be an exported standard launcher; observed launchMode=" + fixture.launchMode);
        require((settings.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0,
            "PackageManager did not seed Settings in an independent task");

        ActivityManager manager = runner.getTargetContext().getSystemService(ActivityManager.class);
        require(manager != null, "ordinary-app task manager is unavailable");
        Set<Integer> previousTasks = taskIds(manager);
        AtomicReference<Boolean> preserveSession = new AtomicReference<>(false);
        runner.runOnMainSync(() -> {
            DesktopSessionService previous = DesktopSessionService.current();
            preserveSession.set(previous != null && (previous.running() || previous.hostRunning() || previous.stopping()));
        });
        // Allocate a separate Activity instance so cleanup cannot finish a user's Main task.
        MainActivity activity = (MainActivity) runner.startActivitySync(new Intent(returnHome)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK));
        int desktopTask = activity.getTaskId();
        require(!previousTasks.contains(desktopTask), "test launch reused an existing desktop task");
        AtomicReference<String> launchError = new AtomicReference<>();
        AtomicReference<AndroidApps> catalog = new AtomicReference<>();
        String component = settings.getComponent().flattenToString();
        try {
            runner.runOnMainSync(() -> catalog.set(new AndroidApps(activity, launchError::set)));
            boolean catalogued = false;
            for (AndroidApps.Entry entry : catalog.get().entries())
                if (component.equals(entry.component)) catalogued = true;
            require(catalogued, "standard Settings fixture is absent from the production launcher catalog");
            evidence.put("loopy_task_id", desktopTask);
            evidence.put("existing_task_ids", new JSONArray(previousTasks));
            evidence.put("existing_session_preserved", preserveSession.get());
            evidence.put("return_api", "PackageManager.getLaunchIntentForPackage");
            evidence.put("return_component", returnHome.getComponent().flattenToString());
            evidence.put("own_task_before", ownTask(manager, desktopTask));
            requireDesktopTop(manager, desktopTask);
            // Seed an existing Settings task through Android's public launcher API.
            runner.runOnMainSync(() -> activity.startActivity(settings));
            awaitForeground("com.android.settings");
            requireDesktopTop(manager, desktopTask);
            evidence.put("own_task_after_seed", ownTask(manager, desktopTask));
            returnToDesktop(returnHome, manager, desktopTask, owner);

            runner.runOnMainSync(() -> catalog.get().launch(component));
            require(launchError.get() == null, "catalog launch failed: " + launchError.get());
            awaitForeground("com.android.settings");
            evidence.put("settings_foreground_after_catalog_launch", true);
            evidence.put("own_task_after_catalog_launch", ownTask(manager, desktopTask));
            requireDesktopTop(manager, desktopTask);
            returnToDesktop(returnHome, manager, desktopTask, owner);
            evidence.put("own_task_after_return", ownTask(manager, desktopTask));
            evidence.put("loopy_foreground_after_return", true);
            evidence.put("existing_settings_task_seeded", true);
        } finally {
            try {
                runner.runOnMainSync(() -> {
                    if (catalog.get() != null) catalog.get().close();
                    if (!preserveSession.get()) activity.stopTerminal();
                });
                if (!preserveSession.get()) awaitSessionStopped();
            } finally {
                runner.runOnMainSync(activity::finish);
                runner.waitForIdleSync();
                awaitTaskClosed(manager, desktopTask);
                require(taskIds(manager).containsAll(previousTasks), "cleanup removed an existing Loopy task");
                evidence.put("test_owned_main_finished", true);
                evidence.put("test_owned_task_closed", true);
                evidence.put("existing_tasks_preserved", true);
                evidence.put("external_settings_task_removed", false);
            }
        }
    }

    private static Set<Integer> taskIds(ActivityManager manager) {
        Set<Integer> result = new HashSet<>();
        for (ActivityManager.AppTask owned : manager.getAppTasks()) {
            int id = owned.getTaskInfo().id;
            if (id >= 0) result.add(id);
        }
        return result;
    }
    private static void awaitTaskClosed(ActivityManager manager, int task) {
        long until = SystemClock.elapsedRealtime() + 8000;
        do {
            if (!taskIds(manager).contains(task)) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("test-owned desktop task remained after finish: " + task);
    }
    private static void awaitSessionStopped() {
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            DesktopSessionService current = DesktopSessionService.current();
            if ((current == null || !current.running() && !current.stopping())
                    && "stopped".equals(NativeBridge.diagnostics())) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("test-owned Linux session did not stop during cleanup");
    }

    private void returnToDesktop(Intent launch, ActivityManager manager, int task, String owner) {
        runner.runOnMainSync(() -> runner.getTargetContext().startActivity(launch));
        awaitForeground(owner);
        requireDesktopTop(manager, task);
    }
    private void awaitForeground(String owner) {
        long until = SystemClock.elapsedRealtime() + 8000;
        do {
            AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                try { if (owner.equals(String.valueOf(root.getPackageName()))) return; }
                finally { root.recycle(); }
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("foreground package did not become " + owner);
    }
    private static ActivityManager.RecentTaskInfo findTask(ActivityManager manager, int task) {
        for (ActivityManager.AppTask owned : manager.getAppTasks()) {
            ActivityManager.RecentTaskInfo info = owned.getTaskInfo();
            if (info.id == task) return info;
        }
        throw new AssertionError("owned desktop task disappeared: " + task);
    }
    private static void requireDesktopTop(ActivityManager manager, int task) {
        ComponentName top = findTask(manager, task).topActivity;
        require(top != null && MainActivity.class.getName().equals(top.getClassName())
            && "dev.loopy.desktop".equals(top.getPackageName()),
            "Android catalog launch polluted the Loopy task with " + top);
    }
    private static JSONObject ownTask(ActivityManager manager, int task) throws Exception {
        ActivityManager.RecentTaskInfo info = findTask(manager, task);
        return new JSONObject().put("task_id", info.id)
            .put("base_activity", info.baseActivity == null ? JSONObject.NULL : info.baseActivity.flattenToString())
            .put("top_activity", info.topActivity == null ? JSONObject.NULL : info.topActivity.flattenToString());
    }
}
