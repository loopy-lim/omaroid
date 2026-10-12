package dev.loopy.desktop;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.accessibility.AccessibilityManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;

/** Contextual public settings, with advanced routes clearly kept as guidance. */
final class DesktopAlternatives {
    static final class Policy {
        enum AccessibilityState { OFF, WAITING, CONNECTED }
        static AccessibilityState accessibility(boolean configured, boolean connected) {
            return connected ? AccessibilityState.CONNECTED : configured ? AccessibilityState.WAITING : AccessibilityState.OFF;
        }
        static boolean attempt(Runnable action, Runnable fallback) {
            try { action.run(); return true; }
            catch (RuntimeException unavailable) {
                if (fallback == null) return false;
                try { fallback.run(); return true; }
                catch (RuntimeException alsoUnavailable) { return false; }
            }
        }
        private Policy() { }
    }

    private final MainActivity activity;
    private final Runnable permissions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private AlertDialog dialog;
    private TextView accessibility, motion, renderer, error;

    private DesktopAlternatives(MainActivity activity, Runnable permissions) {
        this.activity = activity; this.permissions = permissions;
    }
    static AlertDialog show(MainActivity activity) { return show(activity, null); }
    static AlertDialog show(MainActivity activity, Runnable permissions) {
        return new DesktopAlternatives(activity, permissions).show();
    }
    private AlertDialog show() {
        if (activity.isFinishing() || activity.isDestroyed()) return null;
        activity.terminalSurface().releaseInput();
        LinearLayout panel = new LinearLayout(activity); panel.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20); panel.setPadding(padding, padding, padding, padding);
        text(panel, "한 경로가 막혀도 다른 입력 방법으로 계속 사용할 수 있습니다. 필요한 설정만 직접 선택하세요.");
        heading(panel, "현재 사용할 경로");
        TableLayout available = table(panel);
        row(available, "기본 입력", "추가 권한 없이 앱에 전달된 키·터치·마우스를 사용합니다. 마우스 캡처는 데스크톱에 포커스가 있을 때 요청하며, 실제 획득은 Android가 결정합니다.");
        accessibility = row(available, "입력 우선권", "");
        motion = row(available, "모션 우선권", "");
        row(available, "문자 입력", "현재 Android 입력기의 조합·확정 문자를 Linux로 전달합니다. Loopy 전용 기본 입력기는 아직 제공하지 않습니다.");
        row(available, "세션 알림", "거부해도 Linux를 사용할 수 있습니다. 알림 복귀·종료 버튼을 원하면 권한 준비에서 허용하거나 알림 설정을 여세요.");
        renderer = row(available, "화면 출력", "");
        button(panel, "입력 우선권 설정", () -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        button(panel, "물리 키보드 설정", () -> open(new Intent(Settings.ACTION_HARD_KEYBOARD_SETTINGS)));
        button(panel, "입력기 선택", this::chooseIme);
        button(panel, "입력기 설정", () -> open(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        if (permissions != null) button(panel, "알림 · 권한 준비", () -> {
            dialog.dismiss(); permissions.run();
        });
        else button(panel, "알림 설정", () -> open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName())));

        heading(panel, "단축키나 트랙패드가 전달되지 않을 때");
        text(panel, "Meta/Win 키가 Android 동작으로 빠지면 기본 Ctrl+Alt 또는 설정의 다른 modifier를 사용하세요. 앱 메뉴·작업공간 버튼도 사용할 수 있습니다.");
        text(panel, "원시 접점이 없는 트랙패드는 일반 이동·클릭·스크롤을 사용하세요. 접근성 설정만으로 장치가 보내지 않는 여러 손가락 접점을 만들 수는 없습니다.");
        if (Build.VERSION.SDK_INT >= 33) {
            text(panel, "접근성을 켤 때 ‘제한된 설정’으로 막히면, 신뢰할 수 있는 앱인지 확인하고 앱 정보 메뉴의 ‘제한된 설정 허용’을 선택한 뒤 다시 시도하세요.");
            button(panel, "Loopy Desktop 앱 정보", () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:" + activity.getPackageName()))));
        }

        heading(panel, "추가 조건이 필요한 경로 · 안내");
        TableLayout advanced = table(panel);
        row(advanced, "실험적 X11 · Termux", "별도 Termux:X11 화면에서 i3를 실행한 후보이며 Wayland 세션 아님. 실험을 중단했고 기본 실행 경로에서 제외했습니다. 별도 앱·권한·입력·종료 검증이 필요하며 현재 Wayland 데스크톱의 필수 단계가 아닙니다.");
        row(advanced, "Termux native Wayland", "공식 Sway와 Termux:GUI를 사용하는 별도 Wayland 후보입니다. 현재 Loopy에 통합되지 않았으며 플러그인 설치·서명 호환과 실제 키보드·마우스·출력·GPU 검증이 필요합니다.");
        row(advanced, "Android 내부 창 · Shizuku", "Shizuku shell 서비스와 Loopy 접근을 직접 허용하면 현재 Omarchy의 Android 창 브로커를 연결합니다. 서비스 준비와 각 창의 입력·그리기 준비는 별도이며 재부팅 후 Shizuku 시작이 다시 필요합니다.");
        button(panel, "Android 내부 창 연결 관리", () -> DesktopInsideControls.show(activity));
        row(advanced, "root", "이미 root가 있는 기기에 별도 helper를 구현하는 선택입니다. 장치 접근·SELinux·복귀 수단을 확인해야 하며 모든 예약 키나 원시 접점을 보장하지 않습니다.");
        row(advanced, "관리 기기", "Device Owner는 전용 관리 기기의 DPC 등록이 필요합니다. 홈·허용 앱·일부 권한 정책을 관리하지만 전역 입력 권한을 전부 얻는 방식은 아닙니다.");
        row(advanced, "OS / OEM", "플랫폼 서명·OS 통합 또는 제조사가 실제 제공한 키보드 설정이 필요한 경로입니다. 일반 APK 권한 요청과 다르며 기기별 동작 확인이 필요합니다.");
        row(advanced, "USB HID", "사용자가 특정 USB 장치 접근을 허용한 뒤 직접 입력 reader를 구현하는 후보입니다. 현재 미구현이며 기존 Android 키보드 동작과 복귀를 별도로 검증해야 합니다.");
        text(panel, "이 화면은 root·앱 설치·관리 등록·OEM 설정 변경을 실행하지 않습니다. 권한을 모두 자동 부여하는 경로는 없습니다.");
        button(panel, "Shizuku 공식 시작 안내", () -> open(new Intent(Intent.ACTION_VIEW,
            Uri.parse("https://shizuku.rikka.app/guide/setup/"))));

        heading(panel, "백그라운드와 Android 홈 · 선택");
        text(panel, "알림·배터리 예외·기본 홈은 입력 우선권과 별개의 선택입니다. 기본 홈은 홈 버튼으로 돌아오는 경로이며 모든 시스템 키를 가로채지 않습니다. 배터리 예외도 강제 종료나 메모리 회수 뒤 미저장 작업을 복원하지 않습니다.");
        button(panel, "배터리 최적화 설정", () -> open(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)));
        button(panel, "기본 홈 설정", () -> open(new Intent(Settings.ACTION_HOME_SETTINGS)));
        heading(panel, "Android로 돌아가기");
        text(panel, "Ctrl+Alt+Esc 또는 Android 뒤로 가기로 캡처를 풀고 조작 버튼을 엽니다. 대체 방법을 닫은 뒤 데스크톱 버튼으로 돌아가세요. 설정을 거부해도 기본 입력은 계속 사용할 수 있습니다.");
        ScrollView scroll = new ScrollView(activity); scroll.setFillViewport(true); scroll.addView(panel);
        LinearLayout layout = new LinearLayout(activity); layout.setOrientation(LinearLayout.VERTICAL);
        layout.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        error = text(layout, ""); error.setTextColor(0xffb3261e);
        error.setPadding(padding, error.getPaddingTop(), padding, error.getPaddingBottom());
        error.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(android.view.View.GONE);
        dialog = new AlertDialog.Builder(activity).setTitle("대체 방법").setView(layout)
            .setPositiveButton("완료", null).create();
        dialog.setOnDismissListener(ignored -> main.removeCallbacksAndMessages(null));
        try { dialog.show(); refresh(); main.postDelayed(update, 750); return dialog; }
        catch (RuntimeException unavailable) {
            main.removeCallbacksAndMessages(null);
            android.widget.Toast.makeText(activity, "대체 방법을 열 수 없습니다. 권한 준비에서 다시 시도하세요.", android.widget.Toast.LENGTH_LONG).show();
            return null;
        }
    }
    private final Runnable update = new Runnable() {
        public void run() {
            if (dialog == null || !dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
            refresh(); main.postDelayed(this, 750);
        }
    };
    private void refresh() {
        boolean connected;
        try { connected = InputPriorityService.enabled(); }
        catch (RuntimeException unavailable) { connected = false; }
        switch (Policy.accessibility(configured(), connected)) {
            case CONNECTED: accessibility.setText("접근성 서비스 연결됨. 전달된 물리 키를 먼저 처리합니다. 제조사 예약 키의 전달은 별도 확인이 필요합니다."); break;
            case WAITING: accessibility.setText("사용 설정됨 · 연결 대기. 연결되기 전에는 기본 앱 입력으로 사용하세요."); break;
            case OFF: accessibility.setText("꺼짐. 일반 앱 입력으로 사용할 수 있고, 필요한 경우 사용자 접근성 설정에서 선택할 수 있습니다."); break;
        }
        if (Build.VERSION.SDK_INT < 34) motion.setText("Android 13 이하: 공개 접근성 모션 우선권 API 없음. 앱의 일반 마우스·스크롤·터치 경로를 사용하세요.");
        else if (!connected) motion.setText("Android 14 이상 API 지원 · 접근성 연결 필요. 장치가 실제 전달하는 source만 처리할 수 있습니다.");
        else motion.setText("API와 서비스 준비됨. 전체 데스크톱 화면에서 선택한 source만 소유하고 설정·다른 앱에서는 반납합니다.");
        String hostRenderer;
        try { hostRenderer = DesktopPermissionPolicy.rendererSummary(NativeBridge.diagnostics()); }
        catch (RuntimeException | LinkageError unavailable) { hostRenderer = "화면 호스트 상태 확인 불가."; }
        renderer.setText(hostRenderer + "\n" + GuestGraphicsStatus.describe(activity, activity.desktopSessionToken())
            + "\nAndroid 화면 출력과 Linux GL 검사는 별개입니다. Linux GL은 새 세션에서 픽셀 검사 후 llvmpipe/softpipe를 선택하고 실패하면 기본 화면 표시로 돌아갑니다. ‘GPU alternatives / check’에서 창 전달을 검사하세요. CPU 픽셀 검사 통과는 하드웨어 GPU 가속의 수락이 아닙니다.");
    }
    private boolean configured() {
        try {
            AccessibilityManager manager = activity.getSystemService(AccessibilityManager.class);
            if (manager == null) return false;
            for (AccessibilityServiceInfo service : manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
                android.content.pm.ServiceInfo info = service.getResolveInfo().serviceInfo;
                if (activity.getPackageName().equals(info.packageName) && InputPriorityService.class.getName().equals(info.name)) return true;
            }
        } catch (RuntimeException unavailable) { }
        return false;
    }
    private void open(Intent intent) {
        if (blockedByPin()) return;
        if (!Policy.attempt(() -> activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)),
                () -> activity.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))))
            fail("이 기기에서 설정 화면을 열 수 없습니다. Android 설정에서 해당 항목을 직접 선택하세요.");
    }
    private void chooseIme() {
        if (blockedByPin()) return;
        boolean opened = Policy.attempt(() -> {
            if (!activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_INPUT_METHODS))
                throw new IllegalStateException("Input methods unavailable");
            InputMethodManager manager = activity.getSystemService(InputMethodManager.class);
            if (manager == null) throw new IllegalStateException("Input method service unavailable");
            manager.showInputMethodPicker();
        }, () -> activity.startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
        if (!opened) open(new Intent(Settings.ACTION_SETTINGS));
    }
    private boolean blockedByPin() {
        if (!activity.linuxFocusActive()) return false;
        fail("Linux 전용 화면 고정을 먼저 해제하세요. Ctrl+Alt+Esc 또는 터치 메뉴를 사용하세요.");
        return true;
    }
    private void fail(String message) { error.setText(message); error.setVisibility(android.view.View.VISIBLE); }
    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
    private TableLayout table(LinearLayout panel) {
        TableLayout value = new TableLayout(activity); value.setColumnShrinkable(1, true); value.setColumnStretchable(1, true);
        panel.addView(value); return value;
    }
    private TextView row(TableLayout table, String name, String detail) {
        TableRow row = new TableRow(activity);
        TextView label = new TextView(activity); label.setText(name); label.setTextSize(14);
        label.setTypeface(null, android.graphics.Typeface.BOLD); label.setPadding(0, dp(8), dp(12), dp(8));
        TextView body = new TextView(activity); body.setText(detail); body.setTextSize(14); body.setPadding(0, dp(8), 0, dp(8));
        row.addView(label, new TableRow.LayoutParams(dp(92), TableRow.LayoutParams.WRAP_CONTENT));
        row.addView(body, new TableRow.LayoutParams(0, TableRow.LayoutParams.WRAP_CONTENT, 1));
        table.addView(row); return body;
    }
    private TextView text(LinearLayout panel, String value) {
        TextView view = new TextView(activity); view.setText(value); view.setTextSize(14); view.setPadding(0, dp(4), 0, dp(8));
        panel.addView(view); return view;
    }
    private void heading(LinearLayout panel, String value) {
        TextView view = text(panel, value); view.setTextSize(16); view.setTypeface(null, android.graphics.Typeface.BOLD);
        view.setPadding(0, dp(20), 0, dp(6));
    }
    private void button(LinearLayout panel, String value, Runnable action) {
        Button view = new Button(activity); view.setText(value); view.setOnClickListener(ignored -> action.run()); panel.addView(view);
    }
}
