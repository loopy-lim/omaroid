package dev.loopy.desktop;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Build;
import android.os.Looper;
import android.provider.Settings;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.Collator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;

/** One catalog for Android UI and the Wayland launcher; requests must match that catalog. */
public final class AndroidApps implements AutoCloseable {
    public static final class Entry {
        public final String component, label;
        public final int uid;
        Entry(String component, String label, int uid) {
            this.component = component; this.label = label; this.uid = uid;
        }
    }
    private final Activity activity;
    private final Consumer<String> error;
    private final Runnable insideControls;
    private final File directory;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, Entry> apps = new LinkedHashMap<>();
    private final DirectoryEvents.Subscription observer;
    private String token;
    private boolean closed, receiverRegistered;
    private final Runnable packageRefresh = () -> { if (!closed) refresh(); };
    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (closed || intent == null || intent.getData() == null
                    || !"package".equals(intent.getData().getScheme()) || !packageAction(intent.getAction())) return;
            // Only protected framework actions trigger a fresh PM query; extras are never authority.
            main.removeCallbacks(packageRefresh); main.postDelayed(packageRefresh, 150);
        }
    };

    public AndroidApps(Activity activity, Consumer<String> error) {
        this(activity,error,()->error.accept("Android 내부 연결 관리 화면을 사용할 수 없습니다."));
    }
    public AndroidApps(Activity activity, Consumer<String> error, Runnable insideControls) {
        this.activity = activity; this.error = error;this.insideControls = java.util.Objects.requireNonNull(insideControls);
        directory = new File(activity.getFilesDir(), "wayland"); directory.mkdirs();
        observer = DirectoryEvents.observe(directory, path -> main.post(() -> request(path)));
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED); filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED); filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addDataScheme("package");
        try {
            if (Build.VERSION.SDK_INT >= 33) activity.registerReceiver(packages, filter, Context.RECEIVER_EXPORTED);
            else activity.registerReceiver(packages, filter);
            receiverRegistered = true; refresh();
        } catch (RuntimeException failure) { close(); throw failure; }
    }
    private static boolean packageAction(String value) {
        return Intent.ACTION_PACKAGE_ADDED.equals(value) || Intent.ACTION_PACKAGE_REMOVED.equals(value)
            || Intent.ACTION_PACKAGE_CHANGED.equals(value) || Intent.ACTION_PACKAGE_REPLACED.equals(value);
    }
    public List<Entry> entries() { return new ArrayList<>(apps.values()); }
    public void refresh() {
        if (closed) return;
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = activity.getPackageManager().queryIntentActivities(query, 0);
        Collator collator = Collator.getInstance();
        resolved.sort((a, b) -> collator.compare(a.loadLabel(activity.getPackageManager()).toString(), b.loadLabel(activity.getPackageManager()).toString()));
        apps.clear();
        for (ResolveInfo info : resolved) {
            if (!info.activityInfo.exported || info.activityInfo.applicationInfo == null
                    || info.activityInfo.applicationInfo.uid <= 0 || info.activityInfo.applicationInfo.uid == 2000
                    || info.activityInfo.packageName.equals(activity.getPackageName())) continue;
            String component = new ComponentName(info.activityInfo.packageName, info.activityInfo.name).flattenToString();
            String label = info.loadLabel(activity.getPackageManager()).toString().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
            if (apps.size() < 512 && label.length() < 256)
                apps.put(component, new Entry(component, label, info.activityInfo.applicationInfo.uid));
        }
        try { AndroidAppCatalog.publish(directory.toPath(), entries()); }
        catch (IOException failure) { error.accept("Android 앱 검색 목록을 갱신할 수 없습니다."); }
        publishSessionCatalog();
    }
    public void session(String value) {
        if (closed) return;
        token = value != null && value.matches("[A-Za-z0-9-]{1,64}") ? value : null;
        if (token == null) return;
        refresh();
    }
    private void publishSessionCatalog() {
        if (token == null) return;
        StringBuilder catalog = new StringBuilder();
        for (Entry entry : apps.values()) {
            String row = entry.component + "\t" + entry.label + "\t" + entry.uid + "\n";
            if ((catalog.toString() + row).getBytes(StandardCharsets.UTF_8).length > 65536) break;
            catalog.append(row);
        }
        try {
            File destination = new File(directory, "apps-" + token + ".tsv");
            File temporary = new File(directory, destination.getName() + ".new");
            Files.write(temporary.toPath(), catalog.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception failure) { error.accept(failure.getMessage()); }
    }
    public void launch(String component) {
        Entry entry = apps.get(component);
        if (entry == null) { error.accept("설치된 앱 목록에 없는 앱입니다."); return; }
        open(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName.unflattenFromString(entry.component))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
    }
    public void browser() { open(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))); }
    public void settings() { open(new Intent(Settings.ACTION_SETTINGS)); }
    public void wifi() { open(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
    private void web(String url) {
        try {
            java.net.URI value = new java.net.URI(url);
            if (url.length() > 3072 || !("https".equals(value.getScheme()) || "http".equals(value.getScheme()))
                    || value.getHost() == null || value.getRawUserInfo() != null || url.chars().anyMatch(c -> c < 32 || c == 127))
                throw new IllegalArgumentException();
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
            intent.setSelector(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER));
            open(intent);
        } catch (java.net.URISyntaxException | IllegalArgumentException invalid) {
            error.accept("올바른 HTTP/HTTPS 웹 주소가 필요합니다.");
        }
    }
    public void tablet() {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo current = activity.getPackageManager().resolveActivity(home, 0);
        if (current != null && !activity.getPackageName().equals(current.activityInfo.packageName)) { open(home); return; }
        for (ResolveInfo candidate : activity.getPackageManager().queryIntentActivities(home, 0)) {
            if (!activity.getPackageName().equals(candidate.activityInfo.packageName)) {
                open(home.setComponent(new ComponentName(candidate.activityInfo.packageName, candidate.activityInfo.name))); return;
            }
        }
        activity.moveTaskToBack(true);
    }
    private void request(String name) {
        if (closed || token == null || !name.equals("request-" + token)) return;
        try {
            File file = new File(directory, name);
            if (!file.isFile() || file.length() > 4096 || Files.isSymbolicLink(file.toPath())) return;
            String request = readRequest(file.toPath()).trim();
            Files.deleteIfExists(file.toPath());
            if (request.equals("browser")) browser();
            else if (request.equals("settings")) settings();
            else if (request.equals("wifi")) wifi();
            else if (request.equals("inside-backend")) insideControls.run();
            else if (request.startsWith("web\t")) web(request.substring(4));
            else if (request.startsWith("launch\t")) launch(request.substring(7));
        } catch (Exception failure) { error.accept(failure.getMessage()); }
    }
    /** Bound the actual descriptor read even if the file grows after the path check. */
    static String readRequest(Path path) throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate(4097);
        try (SeekableByteChannel input = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            while (bytes.hasRemaining() && input.read(bytes) != -1) { }
        }
        if (bytes.position() > 4096) throw new IOException("Android app request exceeds 4096 bytes");
        bytes.flip();
        return StandardCharsets.UTF_8.newDecoder().decode(bytes).toString();
    }
    private void open(Intent intent) {
        ActivityManager tasks = activity.getSystemService(ActivityManager.class);
        if (tasks != null && tasks.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE) {
            error.accept("Linux 전용 화면 고정을 먼저 해제하세요."); return;
        }
        try { activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (android.content.ActivityNotFoundException | SecurityException failure) { error.accept("앱을 열 수 없습니다: " + failure.getMessage()); }
    }
    @Override public void close() {
        if (closed) return;
        closed = true; token = null;
        try {
            if (receiverRegistered) { receiverRegistered = false; activity.unregisterReceiver(packages); }
        } finally { observer.close(); main.removeCallbacksAndMessages(null); }
    }
}
