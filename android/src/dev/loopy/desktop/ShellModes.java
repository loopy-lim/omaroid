package dev.loopy.desktop;

import android.app.AlertDialog;
import android.widget.Toast;

/** Select terminal presentation while keeping Linux commands and existing sessions. */
final class ShellModes {
    static void choose(MainActivity activity) {
        String[] labels = {"빠른 Linux 프롬프트", "Mac 전체 외형 · 자동 제안/구문 강조"};
        new AlertDialog.Builder(activity).setTitle("터미널 입력 모드")
            .setSingleChoiceItems(labels, NativeShellProfile.mode(activity).equals("mac") ? 1 : 0,
                (dialog, which) -> {
                    try {
                        NativeShellProfile.choose(activity, which == 0 ? "native" : "mac");
                        Toast.makeText(activity, "새로 여는 터미널부터 적용합니다. 기존 터미널과 설정은 유지됩니다.", Toast.LENGTH_LONG).show();
                        dialog.dismiss();
                    } catch (Exception failure) {
                        Toast.makeText(activity, "터미널 설정을 저장하지 못했습니다. 저장 공간을 확인해 주세요.", Toast.LENGTH_LONG).show();
                    }
                })
            .setNegativeButton("닫기", null).show();
    }
    private ShellModes() { }
}
