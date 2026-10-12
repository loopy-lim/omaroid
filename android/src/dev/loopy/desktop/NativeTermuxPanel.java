package dev.loopy.desktop;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Native controls stay small; the companion owns the focused desktop input and display. */
final class NativeTermuxPanel {
    private final NativeDesktopActivity activity;
    private final Handler main = new Handler();
    private final ScrollView screen;
    private final TextView status, note;
    private boolean resumed;
    private String autoOpen = "";

    NativeTermuxPanel(NativeDesktopActivity activity) {
        this.activity = activity;
        LinearLayout panel = new LinearLayout(activity); panel.setOrientation(LinearLayout.VERTICAL);
        int spacing = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        panel.setPadding(spacing, spacing, spacing, spacing);
        text(panel, "Loopy Native · 키보드와 마우스 중심", 17);
        text(panel, "Termux 네이티브 i3 데스크톱을 실행합니다. PRoot를 거치지 않으며 화면과 입력은 Termux:X11이 처리합니다.", 14);
        status = text(panel, "", 14);
        button(panel, "네이티브 시작", () -> run("start"));
        button(panel, "X11 화면 열기", this::showDisplay);
        button(panel, "상태 검사", () -> run("doctor"));
        button(panel, "네이티브 세션 종료", () -> run("stop"));
        text(panel, "처음 준비", 17);
        text(panel, "Termux와 Termux:X11을 설치하고 Termux를 한 번 여세요. 설치 명령을 복사해 Termux에 붙여 넣으면 네이티브 앱과 Loopy 전용 환경을 준비합니다.", 14);
        button(panel, "Termux 공식 설치 안내", () -> open(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/termux/termux-app/releases/tag/v0.118.3"))));
        button(panel, "Termux:X11 공식 설치 안내", () -> open(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/termux/termux-x11/releases"))));
        button(panel, "설치 명령 복사", this::copyInstaller);
        button(panel, "설치 파일 저장", () -> open(new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .setType("application/x-sh").addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_TITLE, "loopy-termux-setup.sh"), 71));
        text(panel, "Loopy에서 실행하려면 Termux 명령 실행 권한과 Termux의 외부 앱 연결을 허용해야 합니다. 이 선택은 Loopy가 Termux 안에서 명령을 실행하게 합니다.", 14);
        button(panel, "Termux 명령 권한 요청", () -> {
            if (!NativeTermuxBridge.installed(activity, NativeTermuxProtocol.PACKAGE)) { message("Termux를 먼저 설치하세요."); return; }
            activity.requestPermissions(new String[]{NativeTermuxProtocol.PERMISSION}, 72);
        });
        button(panel, "Loopy 앱 권한 설정", () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:" + activity.getPackageName()))));
        button(panel, "외부 앱 연결 명령 복사", () -> copy(
            "mkdir -p \"$HOME/.termux\"\np=\"$HOME/.termux/termux.properties\"\n"
            + "if [ -L \"$p\" ]; then echo '설정 symlink는 직접 확인하세요'; else\n"
            + "[ ! -f \"$p\" ] || cp -p \"$p\" \"$p.loopy-backup-$(date +%Y%m%d%H%M%S)\"\n"
            + "printf '\\nallow-external-apps=true\\n' >> \"$p\"\ntermux-reload-settings\nfi\n",
            "Termux에 붙여 넣으면 기존 설정을 백업하고 외부 앱 명령 연결을 허용합니다."));
        button(panel, "Termux 열기", () -> open(new Intent(Intent.ACTION_MAIN)
            .setClassName("com.termux", "com.termux.app.TermuxActivity").addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)));
        text(panel, "키보드와 마우스", 17);
        text(panel, "Ctrl+Alt+Enter는 UTF-8 터미널, Ctrl+Alt+Space는 앱 메뉴, Ctrl+Alt+1…9는 작업공간입니다. X11 창에서는 Esc로 마우스 캡처를 반납합니다. Loopy 입력 우선권을 켰다면 Ctrl+Alt+Esc로 이 제어 화면에 돌아옵니다. Android IME는 X11 입력 설정에서 선택합니다.", 14);
        text(panel, "입력 설정 적용은 선택입니다. X11 화면을 먼저 열고 돌아온 뒤 적용하세요. 다른 X11 창·별도 화면 설정이 있으면 X11 설정에서 직접 조정하세요. 접근성 키 가로채기는 사용자가 별도로 켭니다.", 14);
        button(panel, "X11 입력 설정 적용", () -> run("input"));
        button(panel, "적용한 입력 설정 복원", () -> run("restore"));
        text(panel, "내장 Linux 창은 앱 전환 중 유지됩니다. 성능·메모리가 부족하면 저장 후 내장 세션을 종료하세요. Termux 프로세스 회수·절전과 실제 GPU 성능은 기기에서 확인해야 합니다.", 14);
        button(panel, "Termux 절전·앱 정보", () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:com.termux"))));
        button(panel, "내장 데스크톱으로 돌아가기", () -> activity.startActivity(new Intent(activity, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        note = text(panel, "", 14);
        screen = new ScrollView(activity); screen.setFillViewport(true); screen.addView(panel);
    }
    ScrollView view() { return screen; }
    void resume() { resumed = true; refresh(); main.post(tick); }
    void pause() { resumed = false; main.removeCallbacksAndMessages(null); }
    private final Runnable tick = new Runnable() {
        public void run() {
            if (!resumed) return;
            refresh();
            String request = NativeTermuxBridge.state(activity).getString("request", "");
            if (!autoOpen.isEmpty() && autoOpen.equals(request) && "ready".equals(NativeTermuxBridge.state(activity).getString("status", ""))
                && activity.hasWindowFocus()) { autoOpen = ""; message(NativeTermuxBridge.openDisplay(activity)); }
            main.postDelayed(this, 500);
        }
    };
    private void refresh() {
        NativeTermuxBridge.expire(activity);
        status.setText("Termux " + (NativeTermuxBridge.installed(activity, NativeTermuxProtocol.PACKAGE) ? "설치됨" : "설치 필요")
            + " · X11 " + (NativeTermuxBridge.installed(activity, NativeTermuxProtocol.X11_PACKAGE) ? "설치됨" : "설치 필요")
            + " · 명령 권한 " + (NativeTermuxBridge.permitted(activity) ? "허용됨" : "허용 필요")
            + "\n" + NativeTermuxBridge.state(activity).getString("message", "설치와 권한 준비 후 시작하세요."));
    }
    private void run(String action) {
        String error = NativeTermuxBridge.run(activity, action); message(error);
        autoOpen = error.isEmpty() && action.equals("start") ? NativeTermuxBridge.state(activity).getString("request", "") : "";
        refresh();
    }
    private void showDisplay() {
        run("doctor");
        if ("pending".equals(NativeTermuxBridge.state(activity).getString("status", "")))
            autoOpen = NativeTermuxBridge.state(activity).getString("request", "");
    }
    private byte[] installer() throws Exception {
        try (InputStream input = activity.getAssets().open("loopy-termux-setup.sh"); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int length;
            while ((length = input.read(buffer)) != -1) {
                if (output.size() + length > 60000) throw new IllegalStateException("Installer exceeds clipboard limit");
                output.write(buffer, 0, length);
            }
            return output.toByteArray();
        }
    }
    private void copyInstaller() {
        try { copy("bash <<'LOOPY_TERMUX_SETUP'\n" + new String(installer(), java.nio.charset.StandardCharsets.UTF_8)
            + "\nLOOPY_TERMUX_SETUP\n", "설치 명령을 복사했습니다. Termux에 붙여 넣고 실행하세요."); }
        catch (Exception unavailable) { message("설치 파일을 읽을 수 없습니다. 제공된 설치 파일을 사용하세요."); }
    }
    private void copy(String value, String explanation) {
        ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
        if (clipboard == null || !activity.hasWindowFocus()) { message("현재 화면에서 클립보드를 사용할 수 없습니다."); return; }
        clipboard.setPrimaryClip(ClipData.newPlainText("Loopy native setup", value)); message(explanation);
    }
    void export(Uri uri) {
        try (OutputStream out = activity.getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IllegalStateException("Document unavailable"); out.write(installer());
            message("설치 파일을 저장했습니다. Termux에서 bash loopy-termux-setup.sh로 실행하세요.");
        } catch (Exception unavailable) { message("파일을 저장하지 못했습니다. 다른 문서 위치를 선택하세요."); }
    }
    private void open(Intent intent) { open(intent, -1); }
    private void open(Intent intent, int request) {
        try { if (request < 0) activity.startActivity(intent); else activity.startActivityForResult(intent, request); }
        catch (Exception unavailable) {
            try { activity.startActivity(new Intent(Settings.ACTION_SETTINGS)); message("해당 화면이 없어 Android 설정을 열었습니다."); }
            catch (Exception failure) { message("설정 또는 설치 안내를 열 수 없습니다. 내장 데스크톱을 사용할 수 있습니다."); }
        }
    }
    private void message(String text) { note.setText(text); }
    private TextView text(LinearLayout panel, String text, int size) {
        TextView view = new TextView(activity); view.setText(text); view.setTextSize(size); view.setPadding(0, 12, 0, 8); panel.addView(view); return view;
    }
    private void button(LinearLayout panel, String text, Runnable action) {
        Button button = new Button(activity); button.setText(text); button.setOnClickListener(view -> action.run()); panel.addView(button);
    }
}
