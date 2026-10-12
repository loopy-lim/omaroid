"""Execute catalog launches with framework boundary fixtures, without a device."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))

# Only Android boundaries used by the real AndroidApps catalog are substituted.
# startActivity captures the emitted intent; task behavior is checked on Android.
FIXTURES = {
    "android/app/Activity.java": """
package android.app;
import android.content.Intent;
import android.content.pm.PackageManager;
import java.io.File;
import java.util.ArrayList;
public class Activity extends android.content.Context {
    public File files;
    public final ActivityManager tasks = new ActivityManager();
    public final PackageManager packages = new PackageManager();
    public final ArrayList<Intent> launches = new ArrayList<>();
    public File getFilesDir() { return files; }
    public String getPackageName() { return "dev.loopy.desktop"; }
    public PackageManager getPackageManager() { return packages; }
    public <T> T getSystemService(Class<T> type) { return type.cast(tasks); }
    public void startActivity(Intent intent) { launches.add(intent); }
    public boolean moveTaskToBack(boolean nonRoot) { return true; }
}
""",
    "android/content/Context.java": """
package android.content;
public class Context {
    public static final int RECEIVER_EXPORTED=2;
    public BroadcastReceiver receiver; public IntentFilter filter;
    public int registrations, unregistrations, receiverFlags;
    private final java.util.Map<BroadcastReceiver,IntentFilter> subscriptions=new java.util.LinkedHashMap<>();
    public Intent registerReceiver(BroadcastReceiver value, IntentFilter wanted) {
        return registerReceiver(value,wanted,0);
    }
    public Intent registerReceiver(BroadcastReceiver value, IntentFilter wanted, int flags) {
        if(subscriptions.containsKey(value))throw new IllegalStateException("duplicate receiver");
        subscriptions.put(value,wanted);receiver=value;filter=wanted;receiverFlags=flags;registrations++;return null;
    }
    public void unregisterReceiver(BroadcastReceiver value) {
        if(subscriptions.remove(value)==null)throw new IllegalArgumentException("unknown receiver");
        receiver=null;for(java.util.Map.Entry<BroadcastReceiver,IntentFilter> entry:subscriptions.entrySet()){receiver=entry.getKey();filter=entry.getValue();}unregistrations++;
    }
    public void broadcast(Intent intent) {
        for(java.util.Map.Entry<BroadcastReceiver,IntentFilter> entry:new java.util.LinkedHashMap<>(subscriptions).entrySet())if(entry.getValue().matches(intent))entry.getKey().onReceive(this,intent);
    }
}
""",
    "android/content/BroadcastReceiver.java": """
package android.content;
public abstract class BroadcastReceiver { public abstract void onReceive(Context context,Intent intent); }
""",
    "android/content/IntentFilter.java": """
package android.content;
public class IntentFilter {
    public final java.util.Set<String> actions=new java.util.HashSet<>(),schemes=new java.util.HashSet<>();
    public void addAction(String value){actions.add(value);}
    public void addDataScheme(String value){schemes.add(value);}
    public boolean matches(Intent value){return actions.contains(value.getAction()) && value.getData()!=null && schemes.contains(value.getData().getScheme());}
}
""",
    "android/app/ActivityManager.java": """
package android.app;
public class ActivityManager {
    public static final int LOCK_TASK_MODE_NONE=0, LOCK_TASK_MODE_LOCKED=1, LOCK_TASK_MODE_PINNED=2;
    public int lockTaskMode;
    public int getLockTaskModeState() { return lockTaskMode; }
}
""",
    "android/content/Intent.java": """
package android.content;
import android.net.Uri;
import java.util.HashSet;
public class Intent {
    public static final String ACTION_MAIN="android.intent.action.MAIN", ACTION_VIEW="android.intent.action.VIEW";
    public static final String ACTION_PACKAGE_ADDED="android.intent.action.PACKAGE_ADDED", ACTION_PACKAGE_REMOVED="android.intent.action.PACKAGE_REMOVED", ACTION_PACKAGE_CHANGED="android.intent.action.PACKAGE_CHANGED", ACTION_PACKAGE_REPLACED="android.intent.action.PACKAGE_REPLACED";
    public static final String CATEGORY_LAUNCHER="android.intent.category.LAUNCHER", CATEGORY_HOME="android.intent.category.HOME", CATEGORY_BROWSABLE="android.intent.category.BROWSABLE", CATEGORY_APP_BROWSER="android.intent.category.APP_BROWSER";
    public static final int FLAG_ACTIVITY_NEW_TASK=0x10000000, FLAG_ACTIVITY_RESET_TASK_IF_NEEDED=0x00200000;
    private final String action;
    private final HashSet<String> categories = new HashSet<>();
    private ComponentName component;
    private int flags;
    private Uri data; private Intent selector;
    public Intent(String action) { this.action=action; }
    public Intent(String action, Uri uri) { this(action); data=uri; }
    public Uri getData(){return data;}
    public Intent setData(Uri value){data=value;return this;}
    public void setSelector(Intent value){selector=value;}
    public Intent getSelector(){return selector;}
    public Intent addCategory(String category) { categories.add(category); return this; }
    public Intent setComponent(ComponentName value) { component=value; return this; }
    public Intent addFlags(int value) { flags |= value; return this; }
    public String getAction() { return action; }
    public boolean hasCategory(String category) { return categories.contains(category); }
    public ComponentName getComponent() { return component; }
    public int getFlags() { return flags; }
}
""",
    "android/content/ComponentName.java": """
package android.content;
public class ComponentName {
    private final String owner, name;
    public ComponentName(String owner, String name) { this.owner=owner; this.name=name; }
    public String flattenToString() { return owner+"/"+name; }
    public static ComponentName unflattenFromString(String value) {
        String[] pieces=value.split("/", 2); return new ComponentName(pieces[0], pieces[1]);
    }
}
""",
    "android/content/ActivityNotFoundException.java": """
package android.content;
public class ActivityNotFoundException extends RuntimeException { }
""",
    "android/content/pm/ApplicationInfo.java": """
package android.content.pm;
public class ApplicationInfo { public int uid=12345; }
""",
    "android/content/pm/ActivityInfo.java": """
package android.content.pm;
public class ActivityInfo { public boolean exported; public String packageName, name; public final ApplicationInfo applicationInfo=new ApplicationInfo(); }
""",
    "android/content/pm/ResolveInfo.java": """
package android.content.pm;
public class ResolveInfo {
    public final ActivityInfo activityInfo = new ActivityInfo();
    public String label;
    public CharSequence loadLabel(PackageManager manager) { return label; }
}
""",
    "android/content/pm/PackageManager.java": """
package android.content.pm;
import android.content.Intent;
import java.util.ArrayList;
import java.util.List;
public class PackageManager {
    public final ArrayList<ResolveInfo> installed = new ArrayList<>();
    public ResolveInfo home;
    public int queries;
    public List<ResolveInfo> queryIntentActivities(Intent query, int flags) { queries++;return new ArrayList<>(installed); }
    public ResolveInfo resolveActivity(Intent query, int flags) { return home; }
}
""",
    "android/net/Uri.java": """
package android.net;
public class Uri {private String value;private Uri(String v){value=v;} public static Uri parse(String value) { return new Uri(value); }public String toString(){return value;}public String getScheme(){return value.substring(0,value.indexOf(':'));}}
""",
    "android/os/FileObserver.java": """
package android.os;
public abstract class FileObserver {
    public static final int MOVED_TO=128;
    private static final java.util.Map<String, FileObserver> watches = new java.util.HashMap<>();
    private final String path;
    public FileObserver(String path, int events) { this.path=path; }
    public abstract void onEvent(int event, String path);
    public void startWatching() { watches.put(path, this); }
    public void stopWatching() { watches.remove(path); }
    public static void publish(String directory, String name) {
        FileObserver observer=watches.get(directory);
        if (observer!=null) observer.onEvent(MOVED_TO, name);
    }
}
""",
    "android/os/Handler.java": """
package android.os;
public class Handler {
    private static final java.util.List<Handler> handlers=new java.util.ArrayList<>();
    private final java.util.List<Runnable> delayed=new java.util.ArrayList<>();
    public Handler(Looper looper) { handlers.add(this); }
    public boolean post(Runnable action) { action.run(); return true; }
    public boolean postDelayed(Runnable action,long delay) { delayed.add(action);return true; }
    public void removeCallbacks(Runnable action) { delayed.removeIf(value->value==action); }
    public void removeCallbacksAndMessages(Object token) { delayed.clear(); }
    public static int queued(){int count=0;for(Handler value:handlers)count+=value.delayed.size();return count;}
    public static void drain(){for(Handler value:new java.util.ArrayList<>(handlers)){java.util.List<Runnable> copy=new java.util.ArrayList<>(value.delayed);value.delayed.clear();for(Runnable action:copy)action.run();}}
    public static Runnable take(){for(Handler value:handlers)if(!value.delayed.isEmpty())return value.delayed.remove(0);throw new AssertionError("no queued callback");}
}
""",
    "android/os/Build.java": """
package android.os;
public class Build { public static class VERSION { public static int SDK_INT=36; } }
""",
    "android/os/Looper.java": """
package android.os;
public class Looper { public static Looper getMainLooper() { return new Looper(); } }
""",
    "android/provider/Settings.java": """
package android.provider;
public class Settings { public static final String ACTION_SETTINGS="android.settings.SETTINGS", ACTION_WIFI_SETTINGS="android.settings.WIFI_SETTINGS"; }
""",
}


@unittest.skipUnless((JDK / "bin/javac").is_file() and (JDK / "bin/java").is_file(), "host JDK required")
class AndroidAppTaskTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="loopy-android-app-tasks-")
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.output = Path(cls.temporary.name)
        sources = []
        for relative, content in FIXTURES.items():
            target = cls.output / "fixtures" / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content)
            sources.append(target)
        sources += [ROOT / "android/src/dev/loopy/desktop/AndroidApps.java",
                    ROOT / "android/src/dev/loopy/desktop/DirectoryEvents.java",
                    ROOT / "android/src/dev/loopy/desktop/AndroidAppCatalog.java",
                    ROOT / "tests/java/AndroidAppTaskHostTests.java"]
        compiled = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", str(cls.output),
                                   *map(str, sources)], text=True, capture_output=True, timeout=30)
        if compiled.returncode:
            raise AssertionError(compiled.stdout + compiled.stderr)

    def run_case(self, case):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", str(self.output),
                                 "dev.loopy.desktop.AndroidAppTaskHostTests", case, str(self.output / case)],
                                text=True, capture_output=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_android_catalog_is_visible_to_linux_without_changing_home(self):
        self.run_case("catalog-files")

    def test_inside_catalog_uses_real_uid_and_keeps_external_route_explicit(self):
        self.run_case("inside-catalog")

    def test_foreground_install_republishes_current_session_catalog(self):
        self.run_case("package-add")

    def test_foreground_uninstall_removes_both_owned_launcher_routes(self):
        self.run_case("package-remove")

    def test_package_replacement_coalesces_and_uses_current_pm_uid(self):
        self.run_case("package-burst")

    def test_queued_package_change_uses_current_token(self):
        self.run_case("package-token")

    def test_closed_catalog_ignores_late_events_and_unregisters_once(self):
        self.run_case("package-close")

    def test_package_receiver_keeps_android28_registration_compatible(self):
        self.run_case("package-old-api")

    def test_web_request_keeps_url_and_targets_browser(self):
        self.run_case("web-request")

    def test_invalid_web_links_cannot_launch_android_intents(self):
        self.run_case("invalid-links")

    def test_shared_directory_watchers_survive_registration_and_close(self):
        self.run_case("concurrent-watchers")

    def test_guest_wifi_request_opens_real_android_settings(self):
        self.run_case("wifi-request")

    def test_guest_inside_controls_request_is_current_fixed_and_closed_safe(self):
        self.run_case("inside-controls")

    def test_catalog_launch_requests_existing_independent_task(self):
        self.run_case("catalog-task")

    def test_unknown_component_never_leaves_the_catalog(self):
        self.run_case("unknown-component")

    def test_pinned_screen_blocks_all_external_routes_with_recovery(self):
        self.run_case("pinned-routes")

    def test_managed_locked_screen_blocks_all_external_routes_with_recovery(self):
        self.run_case("locked-routes")

    def test_unpinned_screen_keeps_all_external_routes_available(self):
        self.run_case("unpinned-routes")

    def test_unpinned_browser_uses_an_independent_task(self):
        self.run_case("browser-task")

    def test_unpinned_settings_uses_an_independent_task(self):
        self.run_case("settings-task")

    def test_unpinned_tablet_home_uses_an_independent_task(self):
        self.run_case("tablet-task")


if __name__ == "__main__":
    unittest.main()
