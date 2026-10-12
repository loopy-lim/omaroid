package dev.loopy.desktop;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Fixed native controls; the Linux request can open this panel but cannot grant access. */
final class DesktopInsideControls {
    private static final String SHIZUKU="moe.shizuku.privileged.api";
    private final MainActivity activity;
    private final Handler main=new Handler(Looper.getMainLooper());
    private AlertDialog dialog;
    private TextView status;
    private Button permission,start,stop,diagnose;
    private boolean diagnosticRequested;
    private DesktopInsideControls(MainActivity value) { activity=value; }
    static void show(MainActivity activity) {
        if (!activity.isDestroyed() && !activity.isFinishing()) new DesktopInsideControls(activity).open();
    }
    private AndroidInsideHostController controller() {
        DesktopSessionService service=DesktopSessionService.current();
        return service==null?null:service.insideHost();
    }
    private void open() {
        activity.terminalSurface().suspendPointerOwnership();activity.terminalSurface().releaseInput();
        LinearLayout panel=new LinearLayout(activity);panel.setOrientation(LinearLayout.VERTICAL);
        int spacing=Math.round(20*activity.getResources().getDisplayMetrics().density);
        panel.setPadding(spacing,spacing,spacing,spacing);
        status=new TextView(activity);status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);panel.addView(status);
        TextView guide=new TextView(activity);
        guide.setText("Shizuku에서 무선 디버깅 서비스를 시작하고 Loopy 접근을 허용하세요. 승인된 shell 서비스는 현재 Omarchy 세션에만 연결됩니다. 재부팅 뒤에는 Shizuku를 다시 시작해야 합니다.\n\n브로커 준비와 각 Android 창의 열기·그리기·입력 준비는 별도입니다.");panel.addView(guide);
        button(panel,"Shizuku 열기 · 시작 안내",this::openShizuku);
        permission=button(panel,"Loopy 접근 요청",()-> { AndroidInsideHostController host=controller();if(host!=null)host.requestAccess();refresh(); });
        start=button(panel,"현재 Omarchy에 연결 · 다시 확인",()-> { AndroidInsideHostController host=controller();if(host!=null)host.start();refresh(); });
        stop=button(panel,"Android 내부 연결 종료",()-> { AndroidInsideHostController host=controller();if(host!=null)host.stop(clean->refresh());refresh(); });
        diagnose=button(panel,"연결 오류 확인",()-> {
            AndroidInsideHostController host=controller();diagnosticRequested=true;
            if(host!=null)host.diagnose();refresh();
        });
        dialog=new AlertDialog.Builder(activity).setTitle("Android 내부 창 연결").setView(panel).setNegativeButton("닫기",null).create();
        dialog.setOnDismissListener(value-> { main.removeCallbacksAndMessages(null);activity.terminalSurface().resumePointerOwnership(); });
        dialog.show();DesktopDialogs.fit(activity,dialog,true);tick.run();
    }
    private Button button(LinearLayout parent,String title,Runnable action) {
        Button button=new Button(activity);button.setText(title);button.setOnClickListener(ignored->action.run());parent.addView(button);return button;
    }
    private void openShizuku() {
        activity.afterUnpin(()-> {
            Intent intent=activity.getPackageManager().getLaunchIntentForPackage(SHIZUKU);
            if(intent==null) { activity.showOperationError("Shizuku를 설치한 뒤 공식 안내에 따라 서비스를 시작하세요: shizuku.rikka.app/guide/setup/");return; }
            try { activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch(RuntimeException unavailable) { activity.showOperationError("Shizuku를 열 수 없습니다. Android 앱 목록에서 직접 여세요."); }
        });
    }
    private final Runnable tick=new Runnable() {
        @Override public void run() {
            if(dialog==null || !dialog.isShowing() || activity.isDestroyed())return;
            refresh();main.postDelayed(this,750);
        }
    };
    private void refresh() {
        AndroidInsideHostController host=controller();
        if(host==null) { status.setText("Omarchy 세션을 먼저 시작하세요.");permission.setEnabled(false);start.setEnabled(false);stop.setEnabled(false);diagnose.setEnabled(false);return; }
        host.refresh();AndroidInsideHostController.State state=host.state();
        status.setText(description(state,host.failure())+(diagnosticRequested?diagnosticDescription(host.diagnosticStatus(),host.diagnostic()):""));
        diagnose.setEnabled(host.canDiagnose());
        permission.setEnabled(state==AndroidInsideHostController.State.ACCESS_REQUIRED);
        start.setEnabled(activity.omarchyDesktop() && !host.currentSession().isEmpty()
            && (state==AndroidInsideHostController.State.ERROR || state==AndroidInsideHostController.State.IDLE));
        stop.setEnabled(state==AndroidInsideHostController.State.RUNNING || state==AndroidInsideHostController.State.STARTING
            || state==AndroidInsideHostController.State.CLEANUP_FAILED);
    }
    static String diagnosticDescription(String state,AndroidInsideChildDiagnostic.Snapshot diagnostic) {
        if ("PENDING".equals(state)) return "\n연결 오류 기록을 확인하는 중…";
        if ("NO_FAILURE".equals(state)) return "\n현재 브로커에 기록된 native 오류가 없습니다.";
        if ("DIAGNOSTIC_TIMEOUT".equals(state)) return "\n오류 기록 조회가 지연되고 있습니다.";
        if ("DIAGNOSTIC_UNAVAILABLE".equals(state)) return "\n현재 연결의 오류 기록을 조회할 수 없습니다.";
        if ("AVAILABLE".equals(state) && diagnostic!=null && diagnostic.failure!=null) {
            AndroidInsideChildDiagnostic.Record row=diagnostic.failure;
            return "\n연결 오류: "+row.stage+" · "+row.reason+" · 요청 "+row.sequence;
        }
        return "";
    }
    static String description(AndroidInsideHostController.State state,String failure) {
        switch(state) {
            case NOT_INSTALLED:return "Shizuku가 설치되어 있지 않습니다.";
            case SERVER_STOPPED:return "Shizuku 서비스가 꺼져 있습니다. Shizuku에서 시작하세요.";
            case ACCESS_REQUIRED:return "ACCESS_DENIED".equals(failure)?"Loopy 접근이 거부되었습니다. 원하면 ‘Loopy 접근 요청’에서 다시 선택하세요.":"Shizuku 서비스가 실행 중입니다. Loopy 접근 허용이 필요합니다.";
            case UNSUPPORTED_UID:return "이 연결은 shell UID 2000만 지원합니다. root 서비스는 사용할 수 없습니다.";
            case BINDING:return "Shizuku 사용자 서비스에 연결하는 중…";
            case STARTING:return "현재 세션의 Android 창 브로커 준비를 확인하는 중…";
            case RUNNING:return "Android 창 브로커 준비 완료 · 앱 메뉴에서 내부 창을 여세요.";
            case STOPPING:return "Android 창·입력·브로커를 정리하는 중…";
            case CLEANUP_FAILED:return "이전 브로커 정리를 확인할 수 없습니다. Linux 세션 종료와 새 연결을 보류했습니다. 연결 종료를 다시 확인하세요.";
            case ERROR:return "연결할 수 없습니다. Shizuku 상태와 접근 허용을 확인한 뒤 다시 시도하세요. · "+failure;
            case CLOSED:return "Android 내부 연결 종료";
            default:return "현재 Omarchy 세션에서 이미 승인된 Shizuku 연결을 확인합니다.";
        }
    }
}
