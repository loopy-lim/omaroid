package dev.loopy.desktop;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;

/** Native document setup; the installation service owns work across Activity recreation. */
public final class OmarchySetupActivity extends Activity {
    private static final int PICK_IMAGE = 73;
    private OmarchyRuntimeCatalog catalog;
    private OmarchyInstallService service;
    private TextView status;
    private ProgressBar progress;
    private Button select, cancel;
    private boolean bound;
    private final OmarchyInstallJob.Listener observer = this::show;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        FrameLayout root = new FrameLayout(this);
        ScrollView scroller = new ScrollView(this); scroller.setFillViewport(true);
        FrameLayout content = new FrameLayout(this);
        LinearLayout panel = new LinearLayout(this); panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(16), dp(16), dp(16));
        int width = getResources().getDisplayMetrics().widthPixels;
        if (android.os.Build.VERSION.SDK_INT >= 30) width = getWindowManager().getCurrentWindowMetrics().getBounds().width();
        content.addView(panel, new FrameLayout.LayoutParams(Math.min(dp(560), Math.max(1, width - dp(64))),
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        scroller.addView(content);
        FrameLayout.LayoutParams placement = new FrameLayout.LayoutParams(-1, -1);
        root.addView(scroller, placement); DesktopInsets.install(root, scroller, placement, dp(16));
        text(panel, "Omarchy 설치", 17);
        text(panel, "Omarchy 설치 파일을 선택하면 앱 안에 별도로 설치합니다.", 15);
        try {
            catalog = OmarchyRuntimeCatalog.read(getAssets().open("omarchy-runtime.properties"));
            text(panel, catalog.name + " · " + catalog.release, 15);
            text(panel, "설치 파일 " + OmarchyInstallJob.gib(catalog.spec.archiveBytes)
                + " · 여유 공간 " + OmarchyInstallJob.gib(catalog.spec.requiredSpaceBytes()) + " 필요", 12);
        } catch (IOException | RuntimeException invalid) { catalog = null; }
        status = text(panel, catalog == null ? "설치 정보를 확인하지 못했습니다. 앱 업데이트를 확인해 주세요."
            : "설치 파일을 선택해 주세요.", 15);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100); progress.setContentDescription("설치 파일 읽기 진행률");
        progress.setVisibility(View.GONE); panel.addView(progress);
        select = button(panel, "설치 파일 선택", this::chooseDocument); select.setEnabled(false);
        cancel = button(panel, "설치 취소", () -> {
            if (service != null) startService(new Intent(this, OmarchyInstallService.class).setAction(OmarchyInstallService.CANCEL));
        });
        cancel.setVisibility(View.GONE);
        text(panel, "설치 중에는 다른 화면으로 이동해도 됩니다. 상태와 취소는 알림에서도 확인할 수 있습니다.", 12);
        Button back = new Button(this, null, android.R.attr.borderlessButtonStyle);
        back.setText("돌아가기"); back.setOnClickListener(view -> finish()); panel.addView(back);
        setContentView(root); root.requestApplyInsets();
    }
    @Override protected void onStart() {
        super.onStart();
        bound = bindService(new Intent(this, OmarchyInstallService.class), connection, BIND_AUTO_CREATE);
        if (!bound) status.setText("설치 상태에 연결하지 못했습니다. 이 화면을 다시 열어 주세요.");
    }
    @Override protected void onStop() {
        if (service != null) service.removeListener(observer);
        service = null;
        if (bound) { unbindService(connection); bound = false; }
        super.onStop();
    }
    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((OmarchyInstallService.LocalBinder)binder).service();
            service.addListener(observer);
        }
        public void onServiceDisconnected(ComponentName name) {
            service = null; select.setEnabled(false);
            status.setText("설치 연결이 끊겼습니다. 이 화면을 다시 열어 설치 상태를 확인해 주세요.");
        }
    };
    private void show(OmarchyInstallJob.Snapshot snapshot) {
        status.setText(snapshot.message);
        boolean active = snapshot.active();
        select.setEnabled(catalog != null && !active && snapshot.state != OmarchyInstallJob.State.READY);
        select.setVisibility(snapshot.state == OmarchyInstallJob.State.READY ? View.GONE : View.VISIBLE);
        cancel.setVisibility(active ? View.VISIBLE : View.GONE);
        cancel.setEnabled(snapshot.state != OmarchyInstallJob.State.CANCELLING);
        progress.setVisibility(active ? View.VISIBLE : View.GONE);
        progress.setIndeterminate(active && snapshot.readPercent == 0);
        progress.setProgress(snapshot.readPercent);
    }
    private void chooseDocument() {
        if (catalog == null || service == null || service.snapshot().active()) return;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(picker, PICK_IMAGE); }
        catch (RuntimeException unavailable) { status.setText("파일 선택기를 열지 못했습니다. 화면 고정 상태를 확인해 주세요."); }
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_IMAGE || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (!"content".equals(uri.getScheme())) { status.setText("Android 파일 선택기에서 설치 파일을 선택해 주세요."); return; }
        try {
            // The service takes and journals the offered grant after its own recovery.
            startForegroundService(new Intent(this, OmarchyInstallService.class).setAction(OmarchyInstallService.INSTALL)
                .setData(uri).addFlags(data.getFlags()
                    & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)));
            select.setEnabled(false); status.setText("설치를 준비하는 중…");
        } catch (RuntimeException unavailable) {
            status.setText("설치 파일에 접근하거나 설치를 시작하지 못했습니다. 파일을 다시 선택해 주세요.");
        }
    }
    private TextView text(LinearLayout panel, String value, int size) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size);
        view.setPadding(0, dp(8), 0, dp(8)); panel.addView(view); return view;
    }
    private Button button(LinearLayout panel, String value, Runnable action) {
        Button view = new Button(this); view.setText(value); view.setOnClickListener(clicked -> action.run());
        panel.addView(view); return view;
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
