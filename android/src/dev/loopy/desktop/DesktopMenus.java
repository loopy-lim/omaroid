package dev.loopy.desktop;

import android.app.AlertDialog;
import android.content.Intent;
import android.provider.DocumentsContract;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.ScrollView;
import java.util.ArrayList;
import java.util.List;

/** Small native controls for the Android boundary; Linux windows remain on the Wayland surface. */
final class DesktopMenus {
    private final MainActivity activity;
    private final DesktopCommands commands;
    private final AndroidApps apps;
    private final DesktopPermissions permissions;
    DesktopMenus(MainActivity activity, DesktopCommands commands, AndroidApps apps, DesktopPermissions permissions) {
        this.activity = activity; this.commands = commands; this.apps = apps; this.permissions = permissions;
    }
    void controls() {
        activity.terminalSurface().suspendPointerOwnership(); activity.terminalSurface().releaseInput();
        List<String> labels = new ArrayList<>(); List<Runnable> actions = new ArrayList<>();
        add(labels, actions, "앱", this::launcher);
        add(labels, actions, "Linux 데스크톱 선택", () -> DesktopProfiles.choose(activity));
        add(labels, actions, "터미널 입력 모드", () -> ShellModes.choose(activity));
        add(labels, actions, "키보드 표시 / 숨기기", activity::toggleKeyboard);
        add(labels, actions, "창 조작", this::windows);
        add(labels, actions, "원격 연결 · SSH", () -> commands.launch("remote"));
        add(labels, actions, "원격 화면 · RDP/VNC", () -> commands.launch("remote-desktop"));
        if (activity.omarchyDesktop()) add(labels, actions, "Linux 마이크", () -> DesktopMicrophoneConsent.open(activity));
        if (activity.omarchyDesktop()) add(labels, actions, "Android 내부 창 연결", () -> DesktopInsideControls.show(activity));
        add(labels, actions, "설정", this::settings);
        add(labels, actions, "Linux 전용 · 화면 고정", this::linuxFocus);
        add(labels, actions, "제어 바 표시", activity::openControls);
        add(labels, actions, "데스크톱 입력 재개", activity::openDesktop);
        add(labels, actions, "Android로 돌아가기", activity::returnToAndroid);
        add(labels, actions, "세션 종료", this::confirmStop);
        AlertDialog window = new AlertDialog.Builder(activity).setTitle("데스크톱 제어 · " + activity.linuxFocusStatus())
            .setItems(labels.toArray(new String[0]), (dialog, which) -> activity.getWindow().getDecorView().post(actions.get(which)))
            .setNegativeButton("닫기", null).create();
        window.setOnDismissListener(dialog -> activity.terminalSurface().resumePointerOwnership()); window.show(); DesktopDialogs.fit(activity, window, true);
    }
    private void linuxFocus() {
        new AlertDialog.Builder(activity).setTitle("Linux 전용 사용")
            .setMessage("Android 화면 고정으로 Home·최근 앱 전환을 제한합니다. 시스템 확인 화면에서 직접 허용하세요.\n\nCtrl+Alt+Esc 또는 메뉴의 ‘Android로 돌아가기’로 해제합니다. 키보드 연결이 끊겨도 터치 메뉴를 사용할 수 있습니다. Android의 화면 고정 해제 동작도 유지됩니다.\n\n관리 기기에서 이 앱이 허용된 경우에는 Lock task를 사용합니다. 전원·OEM 예약 키까지 앱이 차단하지는 못합니다.")
            .setPositiveButton("시작", (dialog, which) -> activity.getWindow().getDecorView().post(activity::requestLinuxFocus))
            .setNeutralButton("Android 화면 고정 설정", (dialog, which) -> activity.screenPinSettings())
            .setNegativeButton("취소", null).show();
    }
    private void confirmStop() {
        new AlertDialog.Builder(activity).setTitle("Linux 세션 종료")
            .setMessage("열린 Linux 앱이 종료됩니다. 저장하지 않은 작업을 먼저 저장하세요.")
            .setPositiveButton("세션 종료", (dialog, which) -> activity.stopTerminal()).setNegativeButton("취소", null).show();
    }
    private void windows() {
        String[] labels = {"열린 창", "이전 작업 공간", "다음 작업 공간", "창 전체 화면", "창 띄우기 / 타일", "왼쪽 창", "오른쪽 창",
            "위쪽 창", "아래쪽 창", "너비 늘리기", "너비 줄이기", "높이 늘리기", "높이 줄이기", "현재 창 닫기"};
        String[] jobs = {"", "", "", "fullscreen", "floating", "focus-left", "focus-right", "focus-up", "focus-down",
            "resize-grow-width", "resize-shrink-width", "resize-grow-height", "resize-shrink-height", "close"};
        new AlertDialog.Builder(activity).setTitle("창 조작").setItems(labels, (dialog, which) -> {
            if (which == 0) commands.launch("overview");
            else if (which < 3) commands.workspace(which == 1 ? "prev" : "next");
            else if (which == 13) new AlertDialog.Builder(activity).setTitle("현재 Linux 창 닫기")
                .setMessage("현재 창의 미저장 작업을 확인하세요.").setPositiveButton("닫기", (confirm, selected) -> commands.window("close"))
                .setNegativeButton("취소", null).show();
            else commands.window(jobs[which]);
        }).setNegativeButton("닫기", null).show();
    }
    void launcher() {
        List<String> labels = new ArrayList<>(); List<Runnable> actions = new ArrayList<>();
        add(labels, actions, "터미널", () -> commands.launch("terminal"));
        add(labels, actions, activity.omarchyDesktop() ? "코드 편집기 · Neovim" : "코드 편집기 · Geany", () -> commands.launch("code-ide"));
        add(labels, actions, activity.omarchyDesktop() ? "텍스트 편집기 · Neovim" : "텍스트 편집기", () -> commands.launch("editor"));
        add(labels, actions, activity.omarchyDesktop() ? "브라우저 · Chromium" : "브라우저 · Loopy Browser", () -> commands.launch("browser"));
        add(labels, actions, "Neovim", () -> commands.launch("code"));
        add(labels, actions, "파일", () -> commands.launch("files"));
        add(labels, actions, "시스템 모니터", () -> commands.launch("monitor"));
        add(labels, actions, "열린 창", () -> commands.launch("overview"));
        add(labels, actions, "원격 연결 · SSH", () -> commands.launch("remote"));
        add(labels, actions, "원격 화면 · RDP/VNC", () -> commands.launch("remote-desktop"));
        if (activity.linuxFocusActive()) add(labels, actions, "Android로 돌아가기 · 화면 고정 해제", activity::returnToAndroid);
        else {
            add(labels, actions, "브라우저 · Android", apps::browser);
            add(labels, actions, "공유 파일 · Android", this::sharedFiles);
            apps.refresh();
            if (!activity.omarchyDesktop())
                for (AndroidApps.Entry entry : apps.entries()) add(labels, actions, entry.label + " · Android", () -> apps.launch(entry.component));
        }
        if (activity.omarchyDesktop()) {
            apps.refresh();
            for (AndroidApps.Entry entry : apps.entries())
                add(labels, actions, entry.label + " · Android", () -> {
                    if (!commands.androidInside(entry.component))
                        new AlertDialog.Builder(activity).setTitle("앱을 열 수 없습니다")
                            .setMessage("Omarchy 세션이 준비된 뒤 앱을 다시 열어 주세요.")
                            .setPositiveButton("닫기", null).show();
                });
        }
        activity.terminalSurface().releaseInput();
        new AlertDialog.Builder(activity).setTitle("앱")
            .setItems(labels.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
            .setNegativeButton("닫기", null).show();
    }
    void settings() {
        activity.terminalSurface().releaseInput();
        InputSettings current = InputSettings.load(activity);
        LinearLayout panel = new LinearLayout(activity); panel.setOrientation(LinearLayout.VERTICAL);
        int spacing = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        panel.setPadding(spacing, spacing, spacing, spacing);
        android.widget.Button setup = new android.widget.Button(activity); setup.setText("실사용 준비 · 권한/진단");
        panel.addView(setup);
        android.widget.Button omarchy = new android.widget.Button(activity); omarchy.setText("Omarchy 설치");
        panel.addView(omarchy);
        label(panel, "전환 방식");
        Spinner mode = spinner(panel, new String[]{"자동 · 키보드/트랙패드 연결", "태블릿", "데스크톱"}, activity.modeChoice().ordinal());
        label(panel, "Linux 창 조작용 추가 단축키");
        Spinner modifier = spinner(panel, new String[]{"Ctrl + Alt", "Super / Command · 입력 우선권 필요", "Alt"}, current.modifier.ordinal());
        label(panel, "화면 배율 · 큰 화면에서 글자와 조작 크기 조절");
        int[] scales = {100, 125, 150, 175, 200};
        Spinner scale = spinner(panel, new String[]{"100%", "125%", "150%", "175%", "200%"},
            java.util.Arrays.binarySearch(scales, activity.displayScale()));
        Switch mac = toggle(panel, "Mac 배열 · 물리 Alt=Cmd, Meta=Option", current.macLayout);
        Switch original = toggle(panel, "원본 해상도 · 끄면 글자가 커지고 렌더링 부하 감소", activity.terminalSurface().originalResolution());
        Switch natural = toggle(panel, "자연스러운 스크롤", current.naturalScroll);
        SeekBar pointer = speed(panel, "포인터 속도", current.pointerSpeed);
        SeekBar scroll = speed(panel, "스크롤 속도", current.scrollSpeed);
        label(panel, "테마");
        boolean omarchyProfile = activity.omarchyDesktop();
        String[] themes = omarchyProfile ? new String[]{"Tokyo Night", "Catppuccin", "Nord"} : new String[]{"slate", "forest", "paper"};
        String themeKey = omarchyProfile ? "omarchy-theme" : "theme";
        String selected = activity.getPreferences(0).getString(themeKey, themes[0]);
        Spinner theme = spinner(panel, omarchyProfile ? themes : new String[]{"Slate", "Forest", "Paper"}, java.util.Arrays.asList(themes).indexOf(selected));
        String capability = InputPriorityService.enabled() ? "키보드 우선권 연결됨" : "입력 우선권 꺼짐 · Super가 Android로 전달될 수 있음";
        capability += InputPriorityService.motionSupported() ? "\nAndroid 14+ 트랙패드 우선권 지원" : "\n이 Android 버전은 시스템 트랙패드 제스처 차단 API 미지원";
        label(panel, capability);
        ScrollView scroller = new ScrollView(activity); scroller.setFillViewport(false); scroller.addView(panel);
        AlertDialog window = new AlertDialog.Builder(activity).setTitle("데스크톱 설정").setView(scroller)
            .setPositiveButton("저장", (dialog, which) -> {
                InputSettings value = new InputSettings(InputSettings.Modifier.values()[modifier.getSelectedItemPosition()], natural.isChecked(),
                    (scroll.getProgress() + 25) / 100f, (pointer.getProgress() + 25) / 100f, mac.isChecked());
                value.save(activity); activity.applyInputSettings(value);
                if (!omarchyProfile) commands.modifier(value.modifier.name());
                activity.terminalSurface().originalResolution(original.isChecked());
                activity.displayScale(scales[scale.getSelectedItemPosition()]);
                String name = themes[theme.getSelectedItemPosition()];
                if (!name.equals(selected)) { activity.getPreferences(0).edit().putString(themeKey, name).apply(); commands.theme(name); }
                activity.chooseMode(ModePolicy.Choice.values()[mode.getSelectedItemPosition()]);
            }).setNegativeButton("닫기", null).create();
        setup.setOnClickListener(view -> { window.dismiss(); permissions.show(); });
        omarchy.setOnClickListener(view -> {
            window.dismiss(); activity.startActivity(new Intent(activity, OmarchySetupActivity.class));
        });
        window.show(); DesktopDialogs.fit(activity, window, true);
    }
    private void sharedFiles() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
            DocumentsContract.buildDocumentUri("dev.loopy.desktop.shared", "shared"));
        try { activity.startActivity(intent); }
        catch (android.content.ActivityNotFoundException failure) { activity.showOperationError("문서 앱이 설치되어 있지 않습니다."); }
    }
    private void label(LinearLayout panel, String text) {
        TextView view = new TextView(activity); view.setText(text); view.setTextSize(14); view.setPadding(0, 12, 0, 8); panel.addView(view);
    }
    private Spinner spinner(LinearLayout panel, String[] labels, int selection) {
        Spinner spinner = new Spinner(activity);
        spinner.setMinimumHeight(Math.round(48 * activity.getResources().getDisplayMetrics().density));
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter); spinner.setSelection(Math.max(0, selection)); panel.addView(spinner); return spinner;
    }
    private SeekBar speed(LinearLayout panel, String title, float value) {
        TextView label = new TextView(activity); label.setText(title + " · " + value); panel.addView(label);
        SeekBar bar = new SeekBar(activity); bar.setMax(375); bar.setProgress(Math.round(value * 100) - 25);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar view, int progress, boolean user) { label.setText(title + " · " + (progress + 25) / 100f); }
            public void onStartTrackingTouch(SeekBar view) { }
            public void onStopTrackingTouch(SeekBar view) { }
        });
        panel.addView(bar); return bar;
    }
    private Switch toggle(LinearLayout panel, String text, boolean checked) {
        Switch value = new Switch(activity); value.setText(text); value.setChecked(checked);
        value.setTextSize(17); value.setMinimumHeight(Math.round(48 * activity.getResources().getDisplayMetrics().density));
        panel.addView(value); return value;
    }
    private static void add(List<String> labels, List<Runnable> actions, String label, Runnable action) { labels.add(label); actions.add(action); }
}
