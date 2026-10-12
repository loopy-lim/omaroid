package dev.loopy.desktop;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.content.pm.ResolveInfo;
import java.io.File;
import java.util.ArrayList;

/** The missing task flags must fail against the intent emitted by production. */
public final class AndroidAppTaskHostTests {
    public static void main(String[] args) throws Exception {
        Activity activity = new Activity();
        activity.files = new File(args[1]);
        require(activity.files.mkdirs(), "fixture directory unavailable");
        ResolveInfo installed = new ResolveInfo();
        installed.activityInfo.exported = true;
        installed.activityInfo.packageName = "dev.fixture.settings";
        installed.activityInfo.name = "dev.fixture.settings.MainActivity";
        installed.label = "Settings fixture";
        activity.packages.installed.add(installed);
        ResolveInfo home = new ResolveInfo();
        home.activityInfo.exported = true;
        home.activityInfo.packageName = "dev.fixture.launcher";
        home.activityInfo.name = "dev.fixture.launcher.HomeActivity";
        activity.packages.home = home;
        if ("package-old-api".equals(args[0])) android.os.Build.VERSION.SDK_INT=28;
        ArrayList<String> failures = new ArrayList<>();
        if ("inside-controls".equals(args[0])) { insideControls(activity,failures); return; }
        try (AndroidApps apps = new AndroidApps(activity, failures::add)) {
            if (args[0].startsWith("package-")) {
                packageChange(args[0],activity,apps,installed);
            } else if ("inside-catalog".equals(args[0])) {
                apps.session("inside-fixture");
                java.nio.file.Path runtime=activity.files.toPath().resolve("wayland");
                require(java.nio.file.Files.readString(runtime.resolve("apps-inside-fixture.tsv")).equals(
                    "dev.fixture.settings/dev.fixture.settings.MainActivity\tSettings fixture\t12345\n"),
                    "internal catalog lacks actual PackageManager UID");
                String primary=null,external=null;
                try(java.util.stream.Stream<java.nio.file.Path> files=java.nio.file.Files.list(runtime.resolve("android-apps/applications"))) {
                    for(java.nio.file.Path file:(Iterable<java.nio.file.Path>)files::iterator) {
                        String text=java.nio.file.Files.readString(file);
                        if(text.contains("Name=Settings fixture · Android\n"))primary=text;
                        if(text.contains("Name=Settings fixture · Android 별도 화면\n"))external=text;
                    }
                }
                String encoded=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                    "dev.fixture.settings/dev.fixture.settings.MainActivity".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                require(primary!=null && primary.contains("Exec=/usr/bin/python -B /usr/share/loopy/omarchy-bridge/inside_window.py --component "+encoded+"\n"),
                    "primary Android launcher still leaves the Wayland window");
                require(external!=null && external.contains("platform_action.py launch "+encoded+"\n"),
                    "explicit independent Android route disappeared");
                require(!java.nio.file.Files.exists(activity.files.toPath().resolve("omarchy-home")),"internal catalog changed user HOME");
                installed.activityInfo.applicationInfo.uid=1000;
                installed.label="Settings updated";
                apps.refresh();
                require(java.nio.file.Files.readString(runtime.resolve("apps-inside-fixture.tsv")).equals(
                    "dev.fixture.settings/dev.fixture.settings.MainActivity\tSettings updated\t1000\n"),
                    "refresh leaves the active inside catalog stale after app UID changes");
            } else if ("catalog-files".equals(args[0])) {
                apps.session("catalog-fixture");
                java.nio.file.Path catalog=activity.files.toPath().resolve("wayland/android-apps/applications");
                require(java.nio.file.Files.isDirectory(catalog),"Android apps are absent from the Linux application catalog");
                try(java.util.stream.Stream<java.nio.file.Path> files=java.nio.file.Files.list(catalog)) {
                    require(files.filter(p->p.toString().endsWith(".desktop")).count()>=2,"Android app and explicit web route not published");
                }
                require(!java.nio.file.Files.exists(activity.files.toPath().resolve("omarchy-home")),"publishing launcher entries changed user HOME");
            } else if ("web-request".equals(args[0]) || "invalid-links".equals(args[0])) {
                apps.session("url-fixture");
                java.nio.file.Path request=activity.files.toPath().resolve("wayland/request-url-fixture");
                java.lang.reflect.Method consume=AndroidApps.class.getDeclaredMethod("request",String.class);consume.setAccessible(true);
                if ("web-request".equals(args[0])) {
                    java.nio.file.Files.writeString(request,"web\thttps://www.notion.so/?from=loopy&view=home\n");
                    consume.invoke(apps,request.getFileName().toString());
                    require(activity.launches.size()==1,"web request never reached Android");
                    Intent intent=activity.launches.get(0);
                    require("https://www.notion.so/?from=loopy&view=home".equals(intent.getData().toString()),"web URL changed");
                    require(intent.getSelector()!=null && intent.getSelector().hasCategory(Intent.CATEGORY_APP_BROWSER),"web route may be intercepted by the Notion native app");
                } else for(String url:new String[]{"file:///sdcard/private","intent://unsafe","javascript:alert(1)","https://user:secret@example.com/","https://example.com/\nlaunch\tforeign/Activity","https://"}) {
                    java.nio.file.Files.writeString(request,"web\t"+url+"\n");consume.invoke(apps,request.getFileName().toString());
                    require(activity.launches.isEmpty(),"invalid URL started an Android intent");
                }
            } else if ("concurrent-watchers".equals(args[0])) {
                apps.session("first-session");
                java.nio.file.Path directory=activity.files.toPath().resolve("wayland");
                try (AndroidApps other = new AndroidApps(activity, failures::add)) {
                    other.session("second-session");
                    java.nio.file.Files.writeString(directory.resolve("request-first-session"), "wifi\n");
                    android.os.FileObserver.publish(directory.toString(), "request-first-session");
                    require(activity.launches.size()==1, "second observer swallowed first subscriber's request");
                }
                java.nio.file.Files.writeString(directory.resolve("request-first-session"), "wifi\n");
                android.os.FileObserver.publish(directory.toString(), "request-first-session");
                require(activity.launches.size()==2, "closing another observer removed the active subscription");
                require(failures.isEmpty(), "shared observation reported an error");
            } else if ("wifi-request".equals(args[0])) {
                apps.session("wifi-fixture");
                java.nio.file.Path request = activity.files.toPath().resolve("wayland/request-wifi-fixture");
                java.nio.file.Files.writeString(request, "wifi\n");
                java.lang.reflect.Method consume = AndroidApps.class.getDeclaredMethod("request", String.class);
                consume.setAccessible(true); consume.invoke(apps, request.getFileName().toString());
                require(activity.launches.size() == 1, "Linux Wi-Fi request did not open Android settings");
                require("android.settings.WIFI_SETTINGS".equals(activity.launches.get(0).getAction()), "wrong Wi-Fi settings action");
                require(!java.nio.file.Files.exists(request), "consumed Wi-Fi request was retained");
                require(failures.isEmpty(), "Wi-Fi settings reported an error");
            } else if ("unknown-component".equals(args[0])) {
                apps.launch("dev.fixture.foreign/dev.fixture.foreign.MainActivity");
                require(activity.launches.isEmpty(), "uncatalogued component was launched");
                require(failures.size() == 1, "uncatalogued launch did not report recovery error");
            } else if (args[0].endsWith("-routes")) {
                activity.tasks.lockTaskMode = "pinned-routes".equals(args[0]) ? ActivityManager.LOCK_TASK_MODE_PINNED
                    : "locked-routes".equals(args[0]) ? ActivityManager.LOCK_TASK_MODE_LOCKED : ActivityManager.LOCK_TASK_MODE_NONE;
                Runnable[] routes = {
                    () -> apps.launch("dev.fixture.settings/dev.fixture.settings.MainActivity"),
                    apps::browser, apps::settings, apps::tablet
                };
                for (Runnable route : routes) {
                    int before = activity.launches.size();
                    failures.clear();
                    route.run();
                    if (activity.tasks.lockTaskMode == ActivityManager.LOCK_TASK_MODE_NONE) {
                        require(activity.launches.size() == before + 1, "unpinned external route was blocked");
                        require(failures.isEmpty(), "unpinned external route reported an error");
                    } else {
                        require(activity.launches.size() == before, "locked external route reached startActivity");
                        require(failures.size() == 1 && "Linux 전용 화면 고정을 먼저 해제하세요.".equals(failures.get(0)),
                            "locked external route did not explain unpin recovery: " + failures);
                    }
                }
            } else if ("browser-task".equals(args[0]) || "settings-task".equals(args[0]) || "tablet-task".equals(args[0])) {
                if ("browser-task".equals(args[0])) apps.browser();
                else if ("settings-task".equals(args[0])) apps.settings();
                else apps.tablet();
                require(failures.isEmpty(), "unpinned external route reported an error: " + failures);
                require(activity.launches.size() == 1, "external route did not launch once");
                require((activity.launches.get(0).getFlags() & 0x10000000) != 0,
                    args[0] + " must resume an independent task (FLAG_ACTIVITY_NEW_TASK absent)");
            } else {
                apps.launch("dev.fixture.settings/dev.fixture.settings.MainActivity");
                require(failures.isEmpty(), "catalog launch reported an error: " + failures);
                require(activity.launches.size() == 1, "catalog did not launch one app");
                Intent launched = activity.launches.get(0);
                require(Intent.ACTION_MAIN.equals(launched.getAction()), "launcher action was lost");
                require(launched.hasCategory(Intent.CATEGORY_LAUNCHER), "launcher category was lost");
                require("dev.fixture.settings/dev.fixture.settings.MainActivity".equals(
                    launched.getComponent().flattenToString()), "catalog component was changed");
                require((launched.getFlags() & 0x10000000) != 0,
                    "catalog launch must resume an independent task (FLAG_ACTIVITY_NEW_TASK absent)");
                require((launched.getFlags() & 0x00200000) != 0,
                    "catalog launch must apply launcher task restoration (FLAG_ACTIVITY_RESET_TASK_IF_NEEDED absent)");
            }
        }
        System.out.println(args[0] + " passed");
    }
    private static void packageChange(String mode, Activity activity, AndroidApps apps, ResolveInfo installed) throws Exception {
        apps.session("package-first");
        java.nio.file.Path runtime=activity.files.toPath().resolve("wayland"), first=runtime.resolve("apps-package-first.tsv");
        String original=java.nio.file.Files.readString(first);
        require(activity.registrations==1 && activity.receiver!=null,"foreground package receiver missing");
        require(activity.filter.actions.size()==4 && activity.filter.schemes.equals(java.util.Collections.singleton("package")),"package receiver widened actions/scheme");
        require(activity.receiverFlags==("package-old-api".equals(mode)?0:2),"wrong registration API/flags");
        if ("package-old-api".equals(mode)) return;
        Intent added=new Intent(Intent.ACTION_PACKAGE_ADDED,Uri.parse("package:dev.fixture.added"));
        if ("package-remove".equals(mode)) {
            activity.packages.installed.clear();activity.broadcast(new Intent(Intent.ACTION_PACKAGE_REMOVED,Uri.parse("package:dev.fixture.settings")));
            Handler.drain();require(java.nio.file.Files.readString(first).isEmpty(),"removed package remains in active TSV");
            require(countGenerated(runtime,"Settings fixture")==0,"removed package launcher remains");return;
        }
        ResolveInfo next=new ResolveInfo();next.activityInfo.exported=true;next.activityInfo.packageName="dev.fixture.added";
        next.activityInfo.name="dev.fixture.added.Main";next.activityInfo.applicationInfo.uid=10346;next.label="Added fixture";
        activity.packages.installed.add(next);activity.broadcast(added);
        require(Handler.queued()==1 && java.nio.file.Files.readString(first).equals(original),"package event did not queue one refresh");
        if ("package-close".equals(mode)) {
            android.content.BroadcastReceiver late=activity.receiver;Runnable callback=Handler.take();
            apps.close();apps.close();late.onReceive(activity,added);callback.run();apps.refresh();apps.session("late-session");
            require(activity.unregistrations==1 && activity.receiver==null && Handler.queued()==0,"closed receiver/callback remains");
            require(java.nio.file.Files.readString(first).equals(original) && !java.nio.file.Files.exists(runtime.resolve("apps-late-session.tsv")),"closed catalog wrote files");return;
        }
        if ("package-token".equals(mode)) {
            apps.session("package-second");next.activityInfo.applicationInfo.uid=10347;Handler.drain();
            require(java.nio.file.Files.readString(first).equals(original),"queued refresh rewrote retired token");
            require(java.nio.file.Files.readString(runtime.resolve("apps-package-second.tsv")).contains("Added fixture\t10347\n"),"queued refresh missed current token/UID");return;
        }
        if ("package-burst".equals(mode)) {
            installed.activityInfo.applicationInfo.uid=1000;installed.label="Updated fixture";
            activity.broadcast(new Intent(Intent.ACTION_PACKAGE_REMOVED,Uri.parse("package:dev.fixture.settings")));
            activity.broadcast(new Intent(Intent.ACTION_PACKAGE_REPLACED,Uri.parse("package:dev.fixture.settings")));
            activity.broadcast(new Intent(Intent.ACTION_PACKAGE_CHANGED,Uri.parse("package:dev.fixture.settings")));
            int queries=activity.packages.queries;require(Handler.queued()==1,"package burst was not coalesced");Handler.drain();
            require(activity.packages.queries==queries+1 && java.nio.file.Files.readString(first).contains("Updated fixture\t1000\n"),"burst did not requery current PM identity");
            require(countGenerated(runtime,"Updated fixture")==2,"replacement launcher label stale");return;
        }
        Handler.drain();require(java.nio.file.Files.readString(first).contains("Added fixture\t10346\n"),"foreground install absent from TSV");
        require(countGenerated(runtime,"Added fixture")==2,"foreground install absent from launcher");
        int queries=activity.packages.queries;
        activity.receiver.onReceive(activity,new Intent("foreign.action",Uri.parse("package:dev.fixture.added")));
        activity.receiver.onReceive(activity,new Intent(Intent.ACTION_PACKAGE_ADDED,Uri.parse("content:dev.fixture.added")));
        Handler.drain();require(activity.packages.queries==queries,"unapproved package event queried PM");
        require(activity.launches.isEmpty(),"refresh launched an Android task");
    }
    private static void insideControls(Activity activity, ArrayList<String> errors) throws Exception {
        int[] opens={0};AndroidApps apps=new AndroidApps(activity,errors::add,()->opens[0]++);
        java.nio.file.Path directory=activity.files.toPath().resolve("wayland");apps.session("current");
        for(String[] row:new String[][]{{"other","inside-backend\n"},{"current","inside-backend\tshell\n"},
                {"current","inside-backend\n"}}) {
            java.nio.file.Files.writeString(directory.resolve("request-"+row[0]),row[1]);
            android.os.FileObserver.publish(directory.toString(),"request-"+row[0]);
        }
        require(opens[0]==1,"current payloadless native controls request missing/widened");
        require(activity.launches.isEmpty(),"controls request launched an external activity");
        apps.session("replacement");java.nio.file.Files.writeString(directory.resolve("request-current"),"inside-backend\n");
        android.os.FileObserver.publish(directory.toString(),"request-current");
        require(opens[0]==1,"retired token opened controls");apps.close();
        java.nio.file.Files.writeString(directory.resolve("request-replacement"),"inside-backend\n");
        android.os.FileObserver.publish(directory.toString(),"request-replacement");
        require(opens[0]==1 && errors.isEmpty(),"closed catalog invoked controls");
    }
    private static int countGenerated(java.nio.file.Path runtime,String label) throws Exception {
        int count=0;
        try(java.nio.file.DirectoryStream<java.nio.file.Path> files=java.nio.file.Files.newDirectoryStream(runtime.resolve("android-apps/applications"),"*.desktop")) {
            for(java.nio.file.Path file:files)if(java.nio.file.Files.readString(file).contains("Name="+label+" · Android"))count++;
        }
        return count;
    }
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
