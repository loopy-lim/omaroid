package org.omaroid.surface;

import android.app.AlertDialog;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;

public final class SoloActivity extends SurfaceActivity implements ServiceConnection, ImageStore.Progress {
    private DesktopService.Session session;
    private boolean bound, ending;
    private int retries;
    private LinearLayout overlay;
    private ProgressBar progress;
    private TextView status;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (isFinishing()) return;
        overlay=new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setGravity(Gravity.CENTER);
        overlay.setBackgroundColor(0xff141b22);
        overlay.setClickable(true);
        TextView name=new TextView(this);
        name.setText(isLite() ? "Omaroid Lite" : "Omaroid");
        name.setTextSize(32);
        name.setTextColor(0xff92edc7);
        name.setGravity(Gravity.CENTER_HORIZONTAL);
        overlay.addView(name);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff92edc7));
        LinearLayout.LayoutParams track=new LinearLayout.LayoutParams((int)(260*getResources().getDisplayMetrics().density),-2);
        track.setMargins(0,36,0,24);
        overlay.addView(progress,track);
        status=new TextView(this);
        status.setTextSize(16);
        status.setTextColor(0xffe5edf4);
        status.setGravity(Gravity.CENTER_HORIZONTAL);
        overlay.addView(status);
        addContentView(overlay,new ViewGroup.LayoutParams(-1,-1));
        update("prepare",0);
        if (isLite() && !RemoteImages.preferences(this).contains("url")) {
            configure(true);
        } else startDesktop();
    }

    private boolean isLite() { return RemoteImages.LITE.equals(getPackageName()); }

    private void configure(boolean first) {
        SharedPreferences prefs=RemoteImages.preferences(this);
        LinearLayout fields=new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(24*getResources().getDisplayMetrics().density);
        fields.setPadding(pad,0,pad,0);
        EditText url=new EditText(this);
        url.setHint("https://…/omaroid/");
        url.setSingleLine();
        url.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        boolean repair=first && prefs.getBoolean("repair",false);
        String origin=prefs.getString("url",prefs.getString("activeUrl",RemoteImages.GITHUB));
        if (!repair && origin.equals(RemoteImages.LOCAL)) origin=RemoteImages.GITHUB;
        url.setText(origin);
        if (origin.equals(RemoteImages.GITHUB)) {
            Button address=new Button(this);
            address.setText("설치 위치: GitHub Releases · 변경");
            url.setVisibility(View.GONE);
            address.setOnClickListener(v->{ address.setVisibility(View.GONE); url.setVisibility(View.VISIBLE); url.requestFocus(); });
            fields.addView(address);
        }
        fields.addView(url);
        CheckBox tools=new CheckBox(this);
        tools.setText("개발 도구 포함 · 약 290 MB 추가");
        boolean installedRepair=repair && prefs.contains("active");
        tools.setChecked(prefs.getBoolean(installedRepair ? "activeTools" : "tools",false));
        if (!installedRepair) fields.addView(tools);
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setView(fields);
        if (installedRepair) {
            builder.setTitle("시스템 파일 복구").setPositiveButton("업데이트",null).setNeutralButton("전체 복구",null)
                    .setMessage("업데이트는 바뀌었거나 필수 파일이 빠진 구성 요소만 받습니다. 문제가 계속되면 전체 복구로 설치한 버전을 다시 받아 비교하세요(약 1.5 GB). 홈 폴더는 유지됩니다.");
        } else if (repair) {
            builder.setTitle("시스템 파일 복구").setPositiveButton("복구",null)
                    .setMessage("설치 파일을 다시 받아 비교합니다(약 1.5 GB). 변경된 시스템 이미지는 별도로 보관하고 교체합니다. 홈 폴더는 유지됩니다.");
        } else if (first) {
            builder.setTitle("Arch Linux 설치").setPositiveButton("설치",null)
                    .setMessage("기본 다운로드는 약 1.19 GB입니다. 내부 공간을 6 GB 이상 확보하세요. Wi-Fi 연결을 권장합니다.");
        } else {
            builder.setTitle("시스템 업데이트").setPositiveButton("업데이트 예약",null)
                    .setMessage("다음 실행 때 서명을 확인하고 바뀌었거나 필수 파일이 빠진 구성 요소만 받습니다. 개발 도구를 해제하면 다음 세션에서 연결하지 않습니다.");
        }
        AlertDialog dialog=builder.setNegativeButton("취소",(d,n)->d.cancel()).setOnCancelListener(d->{
            if (repair) {
                SharedPreferences.Editor reset=prefs.edit().remove("repair").remove("update");
                if (prefs.contains("active")) reset.putString("url",prefs.getString("activeUrl",""));
                reset.apply();
            }
            if (first) finish();
        }).show();
        View.OnClickListener confirm=v->{
            String endpoint;
            try { endpoint=RemoteImages.endpoint(url.getText().toString()); }
            catch (IllegalArgumentException invalid) { url.setError("HTTPS 배포 주소를 확인하세요."); return; }
            SharedPreferences.Editor request=prefs.edit().putString("url",endpoint).putBoolean("tools",tools.isChecked()).putBoolean("update",true);
            if (installedRepair && v==dialog.getButton(AlertDialog.BUTTON_POSITIVE)) request.remove("repair");
            request.apply();
            dialog.dismiss();
            if (first) startDesktop(); else notice("다음 시작 때 업데이트합니다.");
        };
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(confirm);
        if (installedRepair) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(confirm);
    }

    private void startDesktop() {
        Intent intent=new Intent(this,DesktopService.class);
        startForegroundService(intent);
        bound=bindService(intent,this,BIND_AUTO_CREATE);
        if (!bound) update("failed",-1);
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        session=(DesktopService.Session)binder;
        session.observe(this);
    }
    @Override public void onServiceDisconnected(ComponentName name) {
        session=null;
        if (!isFinishing()) update("failed",-1);
    }
    @Override String displayTitle() { return "Omaroid"; }
    @Override String closeLabel() { return "데스크톱 종료"; }
    @Override String[] extraActions() {
        String[] items={"웹 브라우저", "터미널", "텍스트 편집기", "Photon Relay", "현재 창 닫기", "이전 이미지 정리…", "시스템 업데이트…"};
        return isLite() ? items : java.util.Arrays.copyOf(items,6);
    }
    @Override void extraAction(int index) {
        switch (index) {
            case 0: startActivity(new Intent(this,BrowserActivity.class)); break;
            case 1: shortcut(28); break;
            case 2: shortcut(46); break;
            case 3: shortcut(34); break;
            case 4: shortcut(16); break;
            case 6: configure(false); break;
            case 5:
                if (session==null || session.obsolete().isEmpty()) { notice("정리할 이전 이미지가 없습니다."); break; }
                java.util.Set<String> versions=session.obsolete();
                new AlertDialog.Builder(this).setTitle("이전 시스템 이미지 "+versions.size()+"개를 지울까요?")
                        .setMessage("다음 실행 때 이전 버전의 Linux 시스템과 그 안의 변경 내용을 삭제합니다. 현재 이미지와 홈 폴더는 유지합니다.")
                        .setPositiveButton("정리 예약",(d,n)->getSharedPreferences("images",MODE_PRIVATE).edit().putStringSet("approved",versions).apply())
                        .setNegativeButton("취소",null).show();
                break;
        }
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.isMetaPressed() && event.getKeyCode()==KeyEvent.KEYCODE_B) {
            if (event.getAction()==KeyEvent.ACTION_DOWN && event.getRepeatCount()==0) extraAction(0);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
    @Override void outputClosed() {
        if (ending || !bound) return;
        if (++retries<=3) {
            overlay.postDelayed(()->{ if (!ending) reopenDisplay(); },300);
            return;
        }
        new AlertDialog.Builder(this).setTitle("화면 연결이 끊겼습니다")
                .setPositiveButton("다시 연결",(d,n)->{ retries=0; reopenDisplay(); })
                .setNegativeButton("종료…",(d,n)->closeDisplay()).show();
    }
    String sessionStage() { return session==null ? "unbound" : session.stage(); }
    void endSession() { if (session!=null) { ending=true; session.end(); } }
    @Override void closeDisplay() {
        new AlertDialog.Builder(this).setTitle("데스크톱을 종료할까요?").setMessage("저장하지 않은 작업은 사라집니다. 계속 실행하려면 홈 화면으로 이동하세요.")
                .setPositiveButton("종료",(d,n)->endSession()).setNegativeButton("취소",null).show();
    }
    @Override public void update(String step, int value) {
        if (isFinishing() || isDestroyed()) return;
        if (step.equals("ready")) { overlay.setVisibility(View.GONE); return; }
        if (step.equals("done")) { ending=true; finish(); return; }
        if (step.equals("failed")) {
            ending=true;
            String reason=value==-2 ? "저장 공간을 6 GB 이상 확보해 주세요." : "데스크톱을 시작하지 못했습니다. 오류 코드: "+value;
            if (isLite()) {
                if (!RemoteImages.preferences(this).contains("active")) RemoteImages.preferences(this).edit().remove("url").apply();
                if (value==-1) reason="서버 주소·연결·이미지 서명을 확인하세요. 다시 시작하면 이전 설치본 또는 중단된 다운로드로 돌아갑니다.";
            }
            AlertDialog.Builder error=new AlertDialog.Builder(this).setTitle("Omaroid").setMessage(reason+"\n홈 파일은 지우지 않았습니다. 앱을 다시 열어 재시도하세요.")
                    .setCancelable(false).setPositiveButton("닫기",(d,n)->finish());
            if (isLite()) {
                error.setNeutralButton("다음 실행에 복구…",(d,n)->{
                    RemoteImages.preferences(this).edit().remove("url").putBoolean("repair",true).apply();
                    finish();
                });
            }
            error.show();
            return;
        }
        if (step.equals("prune")) { notice("이전 이미지 "+value+"개를 정리했습니다."); return; }
        boolean download=step.startsWith("download-");
        String layer=download ? step.substring(9) : step;
        String label=layer.equals("arch") ? "Arch Linux" : layer.equals("tools") ? "개발 도구" : layer.equals("desktop") || layer.equals("surface") ? "데스크톱" : null;
        progress.setIndeterminate(label==null);
        if (label!=null) progress.setProgress(value);
        if (label!=null) status.setText(label+(download ? " 다운로드 중 · " : " 설치 중 · ")+value+"%");
        else status.setText(step.equals("verify") || step.equals("channel") ? "설치 파일 확인 중…" : "데스크톱 준비 중…");
    }
    @Override public void onDestroy() {
        if (session!=null) session.detach(this);
        if (bound) unbindService(this);
        super.onDestroy();
    }
}
