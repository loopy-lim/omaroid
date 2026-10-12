package dev.loopy.desktop;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

/** This visible Activity alone owns explanatory consent and the runtime permission response. */
public final class DesktopMicrophoneConsentActivity extends Activity {
    private static final int RECORD_REQUEST = 731;
    private DesktopSessionService owner;
    private String token;
    private long ticket;
    private boolean resumed, granted;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        owner = DesktopSessionService.current();
        token = owner == null ? "" : owner.desktopToken();
        if (owner == null || !owner.running() || owner.profile() != DisplayProfile.OMARCHY
                || !owner.microphoneAvailable()) {
            fail("실행 중인 Omarchy 세션의 마이크 입력을 준비할 수 없습니다."); return;
        }
        if (owner.microphoneActive()) {
            new AlertDialog.Builder(this).setTitle("Linux 마이크 입력")
                .setMessage("이 세션에 마이크 입력을 허용했습니다. Linux 앱이 입력을 사용할 때 Android 마이크를 시작하고, 사용을 멈추거나 Linux에서 음소거하면 마이크를 해제하고 대기합니다. 허용을 끝내려면 여기서 중지하세요.")
                .setPositiveButton("마이크 중지", (dialog, which) -> { if (current()) owner.stopMicrophone(); finish(); })
                .setNegativeButton("닫기", (dialog, which) -> finish()).setOnCancelListener(dialog -> finish()).show();
        } else {
            new AlertDialog.Builder(this).setTitle("Linux에 마이크 입력 허용")
                .setMessage("현재 Omarchy 세션의 Linux 앱에 마이크 입력을 허용합니다. Linux 앱이 입력을 사용할 때만 Android 마이크를 시작하며, 다른 Android 앱으로 이동해도 허용이 유지됩니다. 소리를 파일로 저장하지 않습니다. Android 사용 표시와 세션 알림에서 확인하고 ‘마이크 중지’로 끝낼 수 있습니다.")
                .setPositiveButton("이 세션에 허용", (dialog, which) -> request())
                .setNegativeButton("취소", (dialog, which) -> finish()).setOnCancelListener(dialog -> finish()).show();
        }
    }
    private boolean current() { return owner != null && owner == DesktopSessionService.current()
        && owner.running() && token.equals(owner.desktopToken()) && !owner.stopping(); }
    private void request() {
        if (!current() || !resumed) { fail("현재 화면에서 다시 마이크 입력을 선택하세요."); return; }
        ticket = owner.requestMicrophoneConsent(token, true);
        if (ticket == 0) { fail("이 세션의 마이크 입력을 시작할 수 없습니다."); return; }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            granted = true; getWindow().getDecorView().post(this::complete);
        } else {
            try { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, RECORD_REQUEST); }
            catch (RuntimeException unavailable) { fail("마이크 권한 창을 열 수 없습니다."); }
        }
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != RECORD_REQUEST || ticket == 0) return;
        if (results.length != 1 || results[0] != PackageManager.PERMISSION_GRANTED) {
            fail("마이크 권한을 허용하지 않아 입력을 시작하지 않았습니다."); return;
        }
        granted = true; getWindow().getDecorView().post(this::complete);
    }
    private void complete() {
        if (!granted || ticket == 0 || !resumed || !hasWindowFocus()) return;
        if (!current() || isFinishing() || isDestroyed() || !owner.approveMicrophoneConsent(ticket, token, true)) {
            fail("세션 또는 화면 상태가 바뀌어 마이크 입력을 시작하지 않았습니다."); return;
        }
        ticket = 0; granted = false; finish();
    }
    @Override public void onResume() { super.onResume(); resumed = true; complete(); }
    @Override public void onPause() { resumed = false; super.onPause(); }
    @Override public void onWindowFocusChanged(boolean focus) { super.onWindowFocusChanged(focus); if (focus) complete(); }
    @Override public void onStop() { cancel(); super.onStop(); }
    @Override public void onDestroy() { cancel(); super.onDestroy(); }
    private void cancel() {
        if (owner != null && ticket != 0) owner.cancelMicrophoneConsent(ticket, token);
        ticket = 0; granted = false;
    }
    private void fail(String message) { cancel(); Toast.makeText(this, message, Toast.LENGTH_LONG).show(); finish(); }
}
