package org.omaroid.surface;

import android.app.AlertDialog;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;

public final class SoloActivity extends SurfaceActivity implements ServiceConnection, ImageStore.Progress {
    private DesktopService.Session session;
    private Workspaces workspaces;
    final Exchange exchange=new Exchange(this);
    private boolean bound, ending, openingFiles, copying;
    private int retries;
    private int clipboardAction=-1;
    private LinearLayout overlay;
    private ProgressBar progress;
    private TextView status;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        workspaces=new Workspaces(this);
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

    boolean isLite() { return RemoteImages.LITE.equals(getPackageName()); }
    boolean hasDesk() { return session!=null && session.hasDesk(); }

    private void configure(boolean first) { configure(first,false); }

    private void configure(boolean first,boolean development) {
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
        if (development) url.setVisibility(View.GONE);
        else if (origin.equals(RemoteImages.GITHUB)) {
            Button address=new Button(this);
            address.setText("설치 위치: GitHub Releases · 변경");
            url.setVisibility(View.GONE);
            address.setOnClickListener(v->{ address.setVisibility(View.GONE); url.setVisibility(View.VISIBLE); url.requestFocus(); });
            fields.addView(address);
        }
        fields.addView(url);
        boolean installedRepair=repair && prefs.contains("active");
        boolean active=installedRepair || (!first && !prefs.getBoolean("update",false));
        CheckBox editor=new CheckBox(this);
        editor.setText("VS Code "+CodeEditor.VERSION+" · Microsoft에서 약 340 MB");
        editor.setChecked(prefs.getBoolean(active ? "activeEditor" : "editor",false));
        fields.addView(editor);
        Button offline=new Button(this);
        if (installedRepair && editor.isChecked()) {
            offline.setText("선택 도구 끄고 오프라인 시작");
            fields.addView(offline);
        }
        ScrollView scroll=new ScrollView(this);
        scroll.addView(fields);
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setView(scroll);
        if (installedRepair) {
            builder.setTitle("시스템 파일 복구").setPositiveButton("업데이트",null).setNeutralButton("전체 복구",null)
                    .setMessage("업데이트는 바뀌었거나 빠진 구성 요소만 받습니다. 전체 복구는 설치한 버전을 다시 받습니다(최대 약 1.3 GB). 오프라인 시작은 설치된 기본 시스템만 사용하며 홈과 VS Code 파일을 지우지 않습니다.");
        } else if (repair) {
            builder.setTitle("시스템 파일 복구").setPositiveButton("복구",null)
                    .setMessage("설치 파일을 다시 받습니다(최대 약 1.3 GB). 변경된 시스템 이미지는 별도로 보관하고 교체합니다. 홈 폴더는 유지됩니다.");
        } else if (development) {
            String current="현재: VS Code "+(prefs.getBoolean("activeEditor",false) ? "사용 중" : "꺼짐")+"\n추가 프로그램과 개발 도구는 데스크톱 터미널에서 sudo pacman -S 이름으로 설치합니다.";
            builder.setTitle("VS Code").setPositiveButton("변경 예약",null)
                    .setMessage(current+"\n다음 시작 때 시스템 업데이트와 함께 적용합니다. 해제한 VS Code는 연결하지 않으며, 나중에 이전 이미지 정리로 삭제할 수 있습니다.");
        } else if (first) {
            builder.setTitle("Arch Linux 설치").setPositiveButton("설치",null)
                    .setMessage("기본 다운로드는 약 0.96 GB입니다. 내부 공간을 6 GB 이상 확보하세요. Wi-Fi 연결을 권장합니다.");
        } else {
            builder.setTitle("시스템 업데이트").setPositiveButton("업데이트 예약",null)
                    .setMessage("다음 실행 때 서명을 확인하고 바뀌었거나 필수 파일이 빠진 구성 요소만 받습니다. VS Code를 해제하면 다음 세션에서 연결하지 않습니다.");
        }
        AlertDialog dialog=builder.setNegativeButton("취소",(d,n)->d.cancel()).setOnCancelListener(d->{
            if (repair) {
                SharedPreferences.Editor reset=prefs.edit().remove("repair").remove("update");
                if (prefs.contains("active")) reset.putString("url",prefs.getString("activeUrl",""));
                reset.apply();
            }
            if (first) finish();
        }).show();
        offline.setOnClickListener(v->{
            RemoteImages.useBase(prefs);
            dialog.dismiss();
            startDesktop();
        });
        View.OnClickListener save=v->{
            String endpoint;
            try { endpoint=RemoteImages.endpoint(url.getText().toString()); }
            catch (IllegalArgumentException invalid) { url.setError("HTTPS 배포 주소를 확인하세요."); return; }
            SharedPreferences.Editor request=prefs.edit().putString("url",endpoint).putBoolean("editor",editor.isChecked()).putBoolean("update",true);
            if (installedRepair && v==dialog.getButton(AlertDialog.BUTTON_POSITIVE)) request.remove("repair");
            request.apply();
            dialog.dismiss();
            if (first) startDesktop(); else notice("다음 시작 때 업데이트합니다.");
        };
        View.OnClickListener confirm=v->{
            if (!editor.isChecked() || prefs.getBoolean("activeEditor",false)) { save.onClick(v); return; }
            new AlertDialog.Builder(this).setTitle("VS Code를 설치할까요?")
                    .setMessage("Microsoft 사용 조건(code.visualstudio.com/license)이 적용됩니다. 설치 중 약 2.1 GB의 추가 여유 공간이 필요합니다. PRoot에서는 Electron 샌드박스 없이 실행하므로 신뢰하는 프로젝트와 확장만 여세요.")
                    .setNeutralButton("사용 조건",(d,n)->{
                        try { startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://code.visualstudio.com/license"))); }
                        catch (ActivityNotFoundException error) { notice("https://code.visualstudio.com/license"); }
                    }).setNegativeButton("취소",null).setPositiveButton("동의하고 계속",(d,n)->save.onClick(v)).show();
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
        String[] items={"웹 브라우저", "터미널", "텍스트 편집기", "Photon Relay", "현재 창 닫기", "클립보드…", "파일 전송·홈 백업…", "이전 이미지 정리…", "시스템 업데이트…", "VS Code", "동영상·녹음", "배터리·발열·외부 화면", "Linux 파일 관리자"};
        int count=!isLite() ? 8 : session!=null && session.hasFileBrowser() ? items.length : 12;
        String[] choices=new String[count+1];
        choices[0]="빠른 실행·작업공간… · F8";
        System.arraycopy(items,0,choices,1,count);
        return choices;
    }
    private void deviceStatus() {
        BatteryManager battery=getSystemService(BatteryManager.class);
        int percent=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        String power=percent<0 ? "알 수 없음" : percent+"%"+(battery.isCharging() ? " · 충전 중" : "");
        Intent state=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (state!=null && state.hasExtra(BatteryManager.EXTRA_TEMPERATURE)) power+=" · "+state.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,0)/10.0+" °C";
        int level=getSystemService(PowerManager.class).getCurrentThermalStatus();
        String[] levels={"없음","약함","보통","심함","위험","긴급","종료 임박"};
        String heat=level>=0 && level<levels.length ? levels[level] : "알 수 없음";
        Display[] screens=getSystemService(android.hardware.display.DisplayManager.class).getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        StringBuilder outputs=new StringBuilder(screens.length==0 ? "연결 안 됨" : "");
        for (Display screen:screens) outputs.append("\n").append(screen.getName()).append(" · ").append(screen.getMode().getPhysicalWidth()).append("×").append(screen.getMode().getPhysicalHeight());
        android.app.ActivityManager.MemoryInfo memory=new android.app.ActivityManager.MemoryInfo();
        getSystemService(android.app.ActivityManager.class).getMemoryInfo(memory);
        String screen="출력 요청: "+outputMode()+"\nAndroid 화면: "+Math.round(getDisplay().getRefreshRate())+" Hz";
        String ram="\n가용 메모리: "+memory.availMem/1048576+" / "+memory.totalMem/1048576+" MiB";
        new AlertDialog.Builder(this).setTitle("기기 상태").setMessage(screen+"\n"+outputStatistics()+ram+"\n배터리: "+power+"\nAndroid 발열 제한: "+heat+"\n외부 화면: "+outputs)
                .setPositiveButton("닫기",null).show();
    }
    @Override void extraAction(int index) {
        if (index==0) workspaces.show();
        else runAction(index-1);
    }
    void runAction(int index) {
        switch (index) {
            case 0: startActivity(new Intent(this,BrowserActivity.class)); break;
            case 1: shortcut(28); break;
            case 2: shortcut(Controls.scan(hasDesk() ? 'n' : 'c')); break;
            case 3: shortcut(34); break;
            case 4: shortcut(16); break;
            case 5:
                new AlertDialog.Builder(this).setTitle("텍스트 클립보드 · 최대 64 KiB")
                        .setItems(new String[]{"Android에서 Linux로 복사", "Linux에서 Android로 복사",
                                "터미널 선택 복사 · Ctrl+Shift+C", "터미널에 붙여넣기 · Ctrl+Shift+V"},(d,n)->{
                            clipboardAction=n;
                            overlay.post(this::runClipboardAction);
                        }).show();
                break;
            case 6:
                if (session==null || ending) return;
                new AlertDialog.Builder(this).setTitle("파일 관리를 위해 데스크톱을 종료할까요?")
                        .setMessage("먼저 작업을 저장하세요. 종료 후 파일을 주고받거나 홈을 백업하고 복원할 수 있습니다.")
                        .setPositiveButton("종료 후 열기",(d,n)->endForFiles())
                        .setNegativeButton("취소",null).show();
                break;
            case 10: startActivity(new Intent(this,MediaActivity.class)); break;
            case 11: deviceStatus(); break;
            case 12: shortcut(Controls.scan('f')); break;
            case 8: configure(false); break;
            case 9:
                if (RemoteImages.preferences(this).getBoolean("activeEditor",false)) shortcut(Controls.scan('e'));
                else configure(false,true);
                break;
            case 7:
                if (session==null || session.obsolete().isEmpty()) { notice("정리할 이전 이미지가 없습니다."); break; }
                java.util.Set<String> versions=session.obsolete();
                new AlertDialog.Builder(this).setTitle("이전 시스템 이미지 "+versions.size()+"개를 지울까요?")
                        .setMessage("다음 실행 때 이전 시스템 이미지와 해제한 VS Code의 설치 파일을 삭제합니다. 현재 이미지와 홈 폴더는 유지합니다.")
                        .setPositiveButton("정리 예약",(d,n)->getSharedPreferences("images",MODE_PRIVATE).edit().putStringSet("approved",versions).apply())
                        .setNegativeButton("취소",null).show();
                break;
        }
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) runClipboardAction();
        else if (workspaces!=null) workspaces.reset();
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (result!=RESULT_OK || data==null) return;
        if (request==Workspaces.LINK_LAYOUT) workspaces.loadLayout(data.getData(),true);
        if (request==Exchange.RECEIVE || request==Exchange.SEND) exchange.result(request,data.getData());
    }

    @Override protected void onResume() {
        super.onResume();
        if (workspaces!=null) workspaces.refreshLayout();
    }

    @Override protected void onPause() {
        clipboardAction=-1;
        super.onPause();
    }

    private void runClipboardAction() {
        if (clipboardAction<0 || !hasWindowFocus() || ending || isFinishing() || isDestroyed()) return;
        int action=clipboardAction;
        clipboardAction=-1;
        if (action<2) copyText(action==0);
        else terminalClipboard(action==3);
    }

    private void copyText(boolean toLinux) {
        if (copying) { notice("클립보드를 복사 중입니다."); return; }
        WaylandClipboard bridge=session==null ? null : session.clipboard();
        if (bridge==null || ending) { notice("데스크톱 준비 후 다시 시도하세요."); return; }
        ClipboardManager manager=getSystemService(ClipboardManager.class);
        ClipData clip;
        try { clip=toLinux ? manager.getPrimaryClip() : null; }
        catch (SecurityException denied) { notice("Android 클립보드에 접근할 수 없습니다."); return; }
        CharSequence source=clip==null || clip.getItemCount()==0 ? null : clip.getItemAt(0).getText();
        if (toLinux && (source==null || source.length()==0)) { notice("Android에서 먼저 텍스트를 복사하세요."); return; }
        copying=true;
        new Thread(()->{
            String result;
            try {
                if (toLinux) { bridge.write(source.toString()); result=""; }
                else result=bridge.read();
            } catch (Exception unavailable) {
                result=null;
            }
            String text=result;
            runOnUiThread(()->{
                copying=false;
                if (ending || isFinishing() || isDestroyed()) return;
                if (text==null) { notice("복사 실패 · 텍스트와 크기(최대 64 KiB)를 확인하세요."); return; }
                if (!toLinux) {
                    if (!hasWindowFocus()) { notice("앱으로 돌아와 다시 복사하세요."); return; }
                    try { manager.setPrimaryClip(ClipData.newPlainText("Omaroid",text)); }
                    catch (SecurityException denied) { notice("Android 클립보드에 접근할 수 없습니다."); return; }
                }
                notice(toLinux ? "Linux에 복사했습니다. 터미널에서 Ctrl+Shift+V로 붙여넣으세요." : "Android에 복사했습니다.");
            });
        },"Clipboard").start();
    }

    void endForFiles() {
        openingFiles=true;
        endSession();
    }

    private void openFiles() {
        startActivity(new Intent(this,HomeActivity.class));
        finish();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (workspaces!=null && !ending && hasWindowFocus() && "ready".equals(sessionStage()) && workspaces.handle(event)) return true;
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
        if (step.equals("done")) {
            ending=true;
            if (openingFiles) openFiles(); else finish();
            return;
        }
        if (step.equals("failed")) {
            ending=true;
            String reason=value==-2 ? "저장 공간을 6 GB 이상 확보해 주세요." : "데스크톱을 시작하지 못했습니다. 오류 코드: "+value;
            if (isLite()) {
                if (!RemoteImages.preferences(this).contains("active")) RemoteImages.preferences(this).edit().remove("url").apply();
                if (value==-1) reason="서버 주소·연결·이미지 서명을 확인하세요. 다시 시작하면 이전 설치본 또는 중단된 다운로드로 돌아갑니다.";
            }
            AlertDialog.Builder error=new AlertDialog.Builder(this).setTitle("Omaroid").setMessage(reason+"\n홈 파일은 지우지 않았습니다. 앱을 다시 열어 재시도하세요.")
                    .setCancelable(false).setPositiveButton("닫기",(d,n)->finish())
                    .setNegativeButton("파일 관리",(d,n)->openFiles());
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
        String label=layer.equals("editor") ? "VS Code" : layer.equals("arch") ? "Arch Linux" : layer.equals("desktop") || layer.equals("surface") ? "데스크톱" : null;
        progress.setIndeterminate(label==null);
        if (label!=null) progress.setProgress(value);
        if (label!=null) status.setText(label+(download ? " 다운로드 중 · " : " 설치 중 · ")+value+"%");
        else if (step.equals("unpack-editor")) status.setText("VS Code 압축을 푸는 중…");
        else status.setText(step.equals("verify") || step.equals("channel") ? "설치 파일 확인 중…" : "데스크톱 준비 중…");
    }
    @Override public void onDestroy() {
        if (session!=null) session.detach(this);
        if (bound) unbindService(this);
        super.onDestroy();
    }
}
