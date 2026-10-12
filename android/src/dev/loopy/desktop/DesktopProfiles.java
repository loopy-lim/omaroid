package dev.loopy.desktop;

import android.app.AlertDialog;
import android.content.Intent;

/** Explicit desktop choice; the running session owns the currently displayed profile. */
final class DesktopProfiles {
    static void choose(MainActivity activity) {
        new AlertDialog.Builder(activity).setTitle("Linux 데스크톱")
            .setItems(new String[]{"현재 데스크톱으로 돌아가기", "Omarchy · Hyprland", "기본 데스크톱 · Sway", "Omarchy 설치"},
                (dialog, which) -> {
                    if (which == 0) activity.openDesktop();
                    else if (which == 3) activity.startActivity(new Intent(activity, OmarchySetupActivity.class));
                    else confirm(activity, which == 1 ? DisplayProfile.OMARCHY : DisplayProfile.DESKTOP);
                }).setNegativeButton("닫기", null).show();
    }

    private static void confirm(MainActivity activity, DisplayProfile profile) {
        new AlertDialog.Builder(activity).setTitle(profile.label + " 열기")
            .setMessage("새 데스크톱이 준비되면 열린 Linux 앱을 종료하고 전환합니다. 미저장 작업을 먼저 저장하세요.\n\n준비에 실패하면 현재 세션을 유지합니다. 각 데스크톱의 파일과 설정은 보존됩니다.")
            .setPositiveButton("열기", (dialog, which) -> activity.chooseDesktop(profile))
            .setNegativeButton("취소", null).show();
    }
}
