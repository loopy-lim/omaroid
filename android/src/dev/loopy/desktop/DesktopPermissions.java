package dev.loopy.desktop;

import android.Manifest;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.app.role.RoleManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Collections;

/** One reopenable, live panel for Android capabilities and user-approved setup. */
final class DesktopPermissions implements AutoCloseable {
    private static final int NOTIFICATION_REQUEST = 701;
    private final MainActivity activity;
    private final SharedPreferences preferences;
    private final DesktopPermissionPolicy policy;
    private final Handler main = new Handler(Looper.getMainLooper());
    private InputDevices.Snapshot input = InputDevices.classify(Collections.emptyList());
    private AlertDialog dialog;
    private AlertDialog alternatives;
    private TextView hardware, accessibility, motion, notification, battery, home, renderer, error;
    private Button notificationButton, homeButton;
    private boolean closed;

    DesktopPermissions(MainActivity activity) {
        this.activity = activity;
        preferences = activity.getSharedPreferences("desktop-permissions", 0);
        policy = new DesktopPermissionPolicy(preferences.getBoolean("setup-seen", false));
    }
    void offer(InputDevices.Snapshot snapshot) {
        if (closed) return;
        input = snapshot;
        policy.observe(snapshot.hasKeyboard, snapshot.hasPointer);
        if (dialog != null && dialog.isShowing()) refresh();
        offerVisible();
    }
    void resumed() {
        if (closed) return;
        if (dialog != null && dialog.isShowing()) refresh();
        main.removeCallbacks(offerLater);
        main.postDelayed(offerLater, 200);
    }
    private final Runnable offerLater = this::offerVisible;
    private void offerVisible() {
        if (!closed && policy.shouldOffer(activity.hasWindowFocus() && !activity.isFinishing())) show();
    }
    void show() {
        if (closed || activity.isFinishing()) return;
        if (alternatives != null) { alternatives.dismiss(); alternatives = null; }
        if (dialog != null && dialog.isShowing()) { refresh(); return; }
        activity.terminalSurface().releaseInput();
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        panel.setPadding(padding, padding, padding, padding);
        text(panel, "키보드와 마우스로 Linux를 사용하기 위한 Android 설정입니다. 필요한 항목만 직접 허용하세요.");
        heading(panel, "연결된 입력 장치"); hardware = text(panel, "");
        heading(panel, "키보드 입력 우선권"); accessibility = text(panel, "");
        text(panel, "Android 접근성에서 ‘Loopy 입력 우선권’을 켜세요. 화면 내용은 읽지 않습니다. 제조사 예약 키는 전달되지 않을 수 있습니다.");
        button(panel, "입력 우선권 설정", () -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), null));
        if (Build.VERSION.SDK_INT >= 33) {
            text(panel, "APK 설치 뒤 Android가 접근성 설정을 제한하면, 앱 정보의 메뉴에서 ‘제한된 설정 허용’을 선택한 뒤 다시 시도하세요.");
            button(panel, "Loopy Desktop 앱 정보", () -> open(appSettings(), null));
        }
        heading(panel, "마우스와 트랙패드"); motion = text(panel, "");
        text(panel, "이동·클릭·스크롤은 Android가 전달하는 이벤트를 사용합니다. 여러 손가락 제스처는 기기가 접점을 제공해야 하며, 모든 시스템 제스처 차단을 보장하지 않습니다.");
        heading(panel, "세션 알림"); notification = text(panel, "");
        text(panel, "알림에서 데스크톱으로 돌아오거나 Linux 세션을 종료할 수 있습니다. 알림을 거부해도 데스크톱은 사용할 수 있습니다.");
        notificationButton = button(panel, "", this::notifications);
        heading(panel, "백그라운드 세션 · 선택"); battery = text(panel, "");
        text(panel, "다른 Android 앱으로 이동해도 실행 중인 Linux 창을 유지합니다. 절전 예외는 화면을 끈 뒤 작업이 중단될 때 선택하세요. 강제 종료와 메모리 회수 뒤 미저장 작업은 복원되지 않습니다.");
        button(panel, "배터리 최적화 설정", () -> open(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), appSettings()));
        heading(panel, "기본 홈 · 선택"); home = text(panel, "");
        text(panel, "Loopy Desktop을 기본 홈으로 선택하면 Android 홈 버튼으로 데스크톱에 돌아옵니다. 메뉴의 ‘Android로 돌아가기’로 기존 Android 홈을 열 수 있습니다.");
        homeButton = button(panel, "기본 홈 선택", this::chooseHome);
        heading(panel, "화면 렌더러"); renderer = text(panel, "");
        text(panel, "Android OpenGL ES는 화면 합성·출력입니다. Linux GL은 새 세션에서 실제 픽셀 검사 후 llvmpipe/softpipe를 선택하고 실패하면 기본 화면 표시로 돌아갑니다. 데스크톱 앱 메뉴의 ‘GPU alternatives / check’에서 GL 창 전달을 별도로 검사하세요. GTK 기본 화면은 호환성 경로를 유지합니다.");
        heading(panel, "Android로 돌아가기");
        text(panel, "전체 화면에도 터치 메뉴가 있습니다. Ctrl+Alt+Esc는 입력 캡처와 Linux 전용 화면 고정을 해제하고 제어 바를 엽니다. 일반 사용에서는 Android 뒤로 가기로 제어 바를 열 수 있습니다. Linux 전용 사용 중에는 뒤로 가기가 제어 메뉴를 열고 화면 고정을 유지합니다. ‘Android로 돌아가기’는 고정을 해제하고, ‘세션 종료’는 Linux 앱을 끝내므로 먼저 작업을 저장하세요.");
        text(panel, "Linux 전용 화면 고정 중에는 외부 Android 설정과 앱을 열 수 없습니다. 먼저 Ctrl+Alt+Esc 또는 터치 메뉴에서 화면 고정을 해제하세요. 일반 화면 고정은 Android의 해제 동작을 유지합니다. 관리 기기의 잠금은 별도 기기 관리 정책에 따릅니다.");
        button(panel, "대체 방법", this::showAlternatives);
        ScrollView scroll = new ScrollView(activity); scroll.setFillViewport(true); scroll.addView(panel);
        LinearLayout layout = new LinearLayout(activity); layout.setOrientation(LinearLayout.VERTICAL);
        layout.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        error = text(layout, ""); error.setTextColor(0xffb3261e);
        error.setPadding(padding, error.getPaddingTop(), padding, error.getPaddingBottom());
        error.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(android.view.View.GONE);
        AlertDialog next = new AlertDialog.Builder(activity).setTitle("실사용 준비 · 권한/진단")
            .setView(layout).setPositiveButton("완료", null).create();
        next.setOnDismissListener(ignored -> { main.removeCallbacks(update); dialog = null; });
        try {
            next.show(); DesktopDialogs.fit(activity, next, true); dialog = next;
            policy.shown(); preferences.edit().putBoolean("setup-seen", true).apply();
            refresh(); main.removeCallbacks(update); main.postDelayed(update, 750);
        } catch (RuntimeException unavailable) {
            dialog = null;
            android.widget.Toast.makeText(activity, "준비 화면을 열 수 없습니다. 설정에서 다시 시도하세요.", android.widget.Toast.LENGTH_LONG).show();
        }
    }
    private final Runnable update = new Runnable() {
        public void run() {
            if (closed || dialog == null || !dialog.isShowing()) return;
            refresh(); main.postDelayed(this, 750);
        }
    };
    private void refresh() {
        if (hardware == null) return;
        hardware.setText("물리 키보드 " + input.keyboardCount + "개 · 마우스/트랙패드 " + input.pointerCount + "개");
        boolean connected = InputPriorityService.enabled();
        accessibility.setText(connected ? "키보드 우선권 연결됨" : configured() ? "사용 설정됨 · 서비스 연결 대기" : "꺼짐 · 기본 Ctrl+Alt 단축키 사용 가능");
        switch (DesktopPermissionPolicy.motionStatus(Build.VERSION.SDK_INT, connected, InputPriorityService.motionEnabled())) {
            case UNSUPPORTED: motion.setText("Android 13 이하 · 공개 트랙패드 우선권 API 없음"); break;
            case DISCONNECTED: motion.setText("Android 14+ API 지원 · 입력 우선권 서비스 연결 필요"); break;
            case AVAILABLE: motion.setText("모션 우선권 준비됨 · 전체 데스크톱 화면에서 적용"); break;
            case ACTIVE: motion.setText("전체 데스크톱 화면에서 모션 우선권 적용 중"); break;
        }
        DesktopPermissionPolicy.NotificationAction action = notificationAction();
        notification.setText(action == DesktopPermissionPolicy.NotificationAction.NONE ? "세션 알림 허용됨" : "세션 알림 꺼짐 · 허용하면 복귀/종료 버튼을 표시합니다.");
        notificationButton.setText(action == DesktopPermissionPolicy.NotificationAction.REQUEST ? "세션 알림 허용" : "알림 설정");
        PowerManager power = activity.getSystemService(PowerManager.class);
        battery.setText(power != null && power.isIgnoringBatteryOptimizations(activity.getPackageName())
            ? "배터리 최적화 예외 설정됨" : "기본 절전 정책 적용 중 · 예외 설정은 선택 사항");
        boolean selectedHome = homeSelected();
        home.setText(selectedHome ? "기본 홈: Loopy Desktop" : "기본 홈: 다른 Android 홈 · 변경은 선택 사항");
        homeButton.setText(selectedHome ? "기본 홈 변경" : "기본 홈 선택");
        String hostRenderer;
        try { hostRenderer = DesktopPermissionPolicy.rendererSummary(NativeBridge.diagnostics()); }
        catch (RuntimeException | LinkageError unavailable) { hostRenderer = "화면 호스트 상태를 확인할 수 없습니다."; }
        renderer.setText(hostRenderer + "\n" + GuestGraphicsStatus.describe(activity, activity.desktopSessionToken()));
    }
    private boolean configured() {
        try {
            AccessibilityManager manager = activity.getSystemService(AccessibilityManager.class);
            if (manager == null) return false;
            for (AccessibilityServiceInfo service : manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
                android.content.pm.ServiceInfo info = service.getResolveInfo().serviceInfo;
                if (activity.getPackageName().equals(info.packageName) && InputPriorityService.class.getName().equals(info.name)) return true;
            }
        } catch (RuntimeException unavailable) { /* The connected service remains the authoritative live signal. */ }
        return false;
    }
    private DesktopPermissionPolicy.NotificationAction notificationAction() {
        boolean granted = Build.VERSION.SDK_INT < 33 || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        NotificationManager manager = activity.getSystemService(NotificationManager.class);
        android.app.NotificationChannel channel = manager == null ? null : manager.getNotificationChannel("desktop_session");
        boolean enabled = manager != null && manager.areNotificationsEnabled()
            && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
        return DesktopPermissionPolicy.notificationAction(Build.VERSION.SDK_INT, granted, enabled,
            preferences.getBoolean("notification-asked", false));
    }
    private void notifications() {
        if (blockedByPin()) return;
        if (notificationAction() == DesktopPermissionPolicy.NotificationAction.REQUEST) {
            preferences.edit().putBoolean("notification-asked", true).apply();
            try { activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_REQUEST); }
            catch (RuntimeException unavailable) { fail("알림 권한 창을 열 수 없습니다. 알림 설정에서 허용하세요."); }
        } else open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName()), appSettings());
    }
    private Intent appSettings() {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:" + activity.getPackageName()));
    }
    private RoleManager homeRole() {
        if (Build.VERSION.SDK_INT < 29) return null;
        try {
            RoleManager manager = activity.getSystemService(RoleManager.class);
            return manager != null && manager.isRoleAvailable(RoleManager.ROLE_HOME) ? manager : null;
        } catch (RuntimeException unavailable) { return null; }
    }
    private boolean homeSelected() {
        try {
            RoleManager role = homeRole();
            if (role != null) return role.isRoleHeld(RoleManager.ROLE_HOME);
            android.content.pm.ResolveInfo info = activity.getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
            return info != null && info.activityInfo != null && activity.getPackageName().equals(info.activityInfo.packageName);
        } catch (RuntimeException unavailable) { return false; }
    }
    private void chooseHome() {
        if (blockedByPin()) return;
        Intent settings = new Intent(Settings.ACTION_HOME_SETTINGS);
        RoleManager role = homeRole();
        if (DesktopPermissionPolicy.homeAction(Build.VERSION.SDK_INT, role != null, homeSelected()) == DesktopPermissionPolicy.HomeAction.ROLE) {
            try { open(role.createRequestRoleIntent(RoleManager.ROLE_HOME), settings); return; }
            catch (RuntimeException unavailable) { /* Unsupported OEM role UI falls back to Home settings. */ }
        }
        open(settings, appSettings());
    }
    private void open(Intent intent, Intent fallback) {
        if (blockedByPin()) return;
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { activity.startActivity(intent); }
        catch (RuntimeException unavailable) {
            if (fallback != null) {
                try { activity.startActivity(fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; }
                catch (RuntimeException alsoUnavailable) { }
            }
            fail("이 기기에 해당 설정 화면이 없습니다. Android 설정에서 Loopy Desktop을 선택하세요.");
        }
    }
    private boolean blockedByPin() {
        if (!activity.linuxFocusActive()) return false;
        fail("Linux 전용 화면 고정을 먼저 해제하세요. Ctrl+Alt+Esc 또는 터치 메뉴를 사용하세요.");
        return true;
    }
    private void fail(String message) {
        if (error != null) { error.setText(message); error.setVisibility(android.view.View.VISIBLE); }
    }
    private void showAlternatives() {
        main.removeCallbacks(update);
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        alternatives = DesktopAlternatives.show(activity, this::show);
    }
    private void heading(LinearLayout panel, String value) {
        TextView view = text(panel, value); view.setTextSize(16); view.setTypeface(null, android.graphics.Typeface.BOLD);
        view.setPadding(0, 24, 0, 6);
    }
    private TextView text(LinearLayout panel, String value) {
        TextView view = new TextView(activity); view.setText(value); view.setTextSize(14); view.setPadding(0, 4, 0, 8);
        panel.addView(view); return view;
    }
    private Button button(LinearLayout panel, String value, Runnable action) {
        Button view = new Button(activity); view.setText(value); view.setOnClickListener(ignored -> action.run()); panel.addView(view); return view;
    }
    @Override public void close() {
        closed = true; main.removeCallbacksAndMessages(null);
        if (dialog != null) dialog.dismiss();
        if (alternatives != null) alternatives.dismiss();
        dialog = null;
        alternatives = null;
    }
}
