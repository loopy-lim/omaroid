package org.omaroid.surface;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.os.Build;
import android.net.Uri;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import android.content.SharedPreferences;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

final class Workspaces {
    private static final Map<String,String> APPS=new LinkedHashMap<>();
    static {
        APPS.put("com.android.chrome","Chrome");
        APPS.put("com.t3tools.t3code","T3 Code");
        APPS.put("com.discord","Discord");
        APPS.put("com.google.android.apps.bard","Gemini");
        APPS.put("dev.loopy.keybridge","Deskweft · 키보드 설정");
    }
    static final int LINK_LAYOUT=7321;
    private static final String SOURCE="layoutDocument";
    private int revision;
    private boolean reading;
    private final SoloActivity activity;
    private final SharedPreferences prefs;
    private final java.util.Set<Long> consumed=new java.util.HashSet<>();

    Workspaces(SoloActivity activity) {
        this.activity=activity;
        prefs=activity.getSharedPreferences("workspaces",0);
    }

    void reset() { consumed.clear(); }

    boolean handle(KeyEvent e) {
        int code=e.getKeyCode();
        long key=((long)e.getDeviceId()<<32) | code;
        if (e.getAction()==KeyEvent.ACTION_UP) return consumed.remove(key);
        if (e.getAction()!=KeyEvent.ACTION_DOWN || e.getRepeatCount()!=0) return consumed.contains(key);
        boolean command=e.hasModifiers(KeyEvent.META_META_ON);
        boolean alternate=e.hasModifiers(KeyEvent.META_CTRL_ON|KeyEvent.META_ALT_ON);
        Runnable action;
        if ((code==KeyEvent.KEYCODE_F8 && e.hasNoModifiers()) || (code==KeyEvent.KEYCODE_SPACE && (command || alternate))) action=this::show;
        else if (command && code==KeyEvent.KEYCODE_B) action=()->activity.runAction(0);
        else if ((command || alternate) && code>=KeyEvent.KEYCODE_1 && code<=KeyEvent.KEYCODE_9) {
            String app=assigned(code-KeyEvent.KEYCODE_1+1);
            if (app==null) return false;
            action=()->launch(app);
        } else return false;
        consumed.add(key);
        action.run();
        return true;
    }

    private String assigned(int slot) {
        String app=prefs.getString("slot"+slot,"");
        return APPS.containsKey(app) ? app : null;
    }

    private void launch(String app) {
        PackageManager pm=activity.getPackageManager();
        try {
            if (Build.VERSION.SDK_INT>=33) {
                activity.startIntentSender(pm.getLaunchIntentSenderForPackage(app),null,0,0,0);
            } else {
                Intent intent=pm.getLaunchIntentForPackage(app);
                if (intent==null) throw new ActivityNotFoundException();
                activity.startActivity(intent);
            }
        } catch (ActivityNotFoundException | IntentSender.SendIntentException | SecurityException unavailable) {
            activity.notice(APPS.get(app)+" 앱을 열 수 없습니다. 설치 상태를 확인하세요.");
        }
    }

    private String layout() {
        String[] slots=new String[9];
        for (int i=0;i<slots.length;i++) {
            String id=assigned(i+1);
            slots[i]=id==null ? "linux" : id;
        }
        return String.join("\n",slots);
    }

    static String[] parseLayout(String value) {
        if (value.indexOf('\0')>=0) return null;
        String[] slots=value.trim().split("\\r?\\n",-1);
        if (slots.length!=9) return null;
        for (String id:slots) if (!id.equals("linux") && !APPS.containsKey(id)) return null;
        return slots;
    }

    private void saveLayout(String[] slots, String source) {
        revision++;
        SharedPreferences.Editor editor=prefs.edit().putString(SOURCE,source);
        for (int i=0;i<slots.length;i++) editor.putString("slot"+(i+1),slots[i]);
        editor.apply();
    }

    private boolean canEdit() {
        if (!reading && !linked()) return true;
        activity.notice("배치 파일을 읽는 중이거나 연결돼 있습니다. 연결 해제 후 수정하세요.");
        return false;
    }

    private void applyLayout(String[] slots) {
        if (!canEdit()) return;
        saveLayout(slots,null);
        configure();
    }

    private boolean linked() { return prefs.contains(SOURCE); }

    private void linkSettings() {
        if (linked()) {
            new AlertDialog.Builder(activity).setTitle("배치 파일 연결 해제")
                    .setMessage("현재 숫자 연결은 유지하고 파일 읽기 권한을 반환합니다.")
                    .setNegativeButton("취소",null).setPositiveButton("연결 해제",(d,n)->{
                        Uri uri=Uri.parse(prefs.getString(SOURCE,""));
                        revision++;
                        prefs.edit().remove(SOURCE).apply();
                        try { activity.getContentResolver().releasePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                        catch (SecurityException revoked) { activity.notice("이미 읽기 권한이 해제되었습니다."); }
                    }).show();
            return;
        }
        new AlertDialog.Builder(activity).setTitle("작업공간 배치 파일 연결")
                .setMessage("신뢰하는 텍스트 파일을 선택하세요. 1~9번 앱 연결을 교체하고 앱에 돌아올 때 다시 읽습니다. 파일에 쓰거나 앱을 자동 실행하지 않습니다. 연결 중에는 파일에서만 수정할 수 있습니다.")
                .setNegativeButton("취소",null).setPositiveButton("파일 선택",(d,n)->{
                    Intent open=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("text/plain").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    try { activity.startActivityForResult(open,LINK_LAYOUT); }
                    catch (ActivityNotFoundException missing) { activity.notice("파일 선택기를 열 수 없습니다."); }
                }).show();
    }

    void refreshLayout() {
        if (linked() && !reading) loadLayout(Uri.parse(prefs.getString(SOURCE,"")),false);
    }

    static String[] readLayout(InputStream input) throws IOException {
        byte[] buffer=new byte[1025];
        int length=0;
        while (length<buffer.length) {
            int count=input.read(buffer,length,buffer.length-length);
            if (count<0) break;
            if (count==0) throw new IOException("No progress");
            length+=count;
        }
        if (length>1024) return null;
        return parseLayout(new String(buffer,0,length,StandardCharsets.UTF_8));
    }

    void loadLayout(Uri uri, boolean first) {
        if (uri==null || !"content".equals(uri.getScheme()) || reading || (first && linked())) return;
        reading=true;
        int request=++revision;
        new Thread(()->{
            String[] result=null;
            try (InputStream input=activity.getContentResolver().openInputStream(uri)) {
                if (input!=null) result=readLayout(input);
            } catch (IOException | RuntimeException unavailable) { result=null; }
            String[] slots=result;
            activity.runOnUiThread(()->{
                reading=false;
                if (activity.isDestroyed() || activity.isFinishing() || revision!=request) return;
                if (slots==null) { activity.notice("배치 파일을 읽을 수 없거나 형식이 다릅니다. 기존 연결을 유지합니다."); return; }
                if (first) {
                    try { activity.getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                    catch (SecurityException denied) { activity.notice("지속적인 읽기가 가능한 파일을 선택하세요."); return; }
                } else if (layout().equals(String.join("\n",slots))) return;
                saveLayout(slots,uri.toString());
                activity.notice("작업공간 배치를 파일에서 적용했습니다.");
            });
        },"WorkspaceLayout").start();
    }

    private void preview() {
        EditText port=new EditText(activity);
        port.setSingleLine();
        port.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        port.setHint("예: 3000, 4173, 5173");
        port.setText(prefs.getString("previewPort",""));
        port.selectAll();
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("localhost 포트")
                .setView(port).setPositiveButton("열기",null).setNegativeButton("취소",null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=port.getText().toString();
            String url=BrowserActivity.previewUrl("http://localhost:"+value+"/");
            if (url==null || !value.matches("[0-9]{4,5}")) {
                port.setError("사용 가능한 개발 서버 포트를 입력하세요."); return;
            }
            prefs.edit().putString("previewPort",value).apply();
            dialog.dismiss();
            activity.startActivity(new Intent(activity,BrowserActivity.class).putExtra("previewUrl",url));
        });
    }

    private void preset() {
        new AlertDialog.Builder(activity).setTitle("개발용 배치를 적용할까요?")
                .setMessage("2 Chrome · 3 T3 Code · 4 Discord · 6 Gemini\n나머지는 Linux 작업공간으로 지정합니다. 기존 숫자 연결을 교체하며 앱을 설치하거나 실행하지 않습니다.")
                .setNegativeButton("취소",null)
                .setPositiveButton("적용",(d,n)->applyLayout(new String[]{"linux","com.android.chrome","com.t3tools.t3code","com.discord","linux","com.google.android.apps.bard","linux","linux","linux"})).show();
    }

    private void editLayout() {
        EditText text=new EditText(activity);
        text.setText(layout());
        text.setSelectAllOnFocus(true);
        text.setMaxLines(9);
        text.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("작업공간 배치 복사·붙여넣기")
                .setMessage("1~9번 순서로 한 줄에 linux 또는 앱 ID를 입력하세요. 적용하면 현재 연결을 교체합니다.")
                .setView(text).setNegativeButton("취소",null).setPositiveButton("적용",null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String[] slots=parseLayout(text.getText().toString());
            if (slots==null) { text.setError("지원하는 앱 ID 또는 linux를 9줄 입력하세요."); return; }
            dialog.dismiss();
            applyLayout(slots);
        });
    }

    private void configure() {
        if (linked()) { linkSettings(); return; }
        String[] labels=new String[9];
        for (int i=1;i<=9;i++) labels[i-1]=i+" · "+APPS.getOrDefault(assigned(i),"Linux");
        new AlertDialog.Builder(activity).setTitle("숫자 단축키 연결 · Super 또는 Ctrl+Alt")
                .setNeutralButton("배치 복사·붙여넣기",(d,n)->editLayout())
                .setPositiveButton("개발용 배치",(d,n)->preset())
                .setNegativeButton("완료",null)
                .setItems(labels,(d,index)->{
                    Map<String,String> options=new LinkedHashMap<>();
                    options.put("","Linux 작업공간 "+(index+1));
                    options.putAll(APPS);
                    new AlertDialog.Builder(activity).setTitle((index+1)+"번에 연결할 앱")
                            .setItems(options.values().toArray(new String[0]),(dialog,n)->{
                                if (!canEdit()) return;
                                revision++;
                                prefs.edit().putString("slot"+(index+1),options.keySet().toArray(new String[0])[n]).apply();
                                configure();
                            }).show();
                }).show();
    }

    void show() {
        Map<String,Runnable> actions=new LinkedHashMap<>();
        actions.put("터미널 · Terminal",()->activity.runAction(1));
        if (activity.hasDesk()) actions.put("개발 셸 · Git, SSH, tmux",()->activity.shortcut(Controls.scan('d')));
        if (activity.isLite()) actions.put("VS Code",()->activity.runAction(10));
        actions.put("텍스트 편집기 · nano",()->activity.runAction(2));
        actions.put("웹 브라우저 · WebView",()->activity.runAction(0));
        if (activity.hasDesk()) actions.put("개발 서버 미리보기 · localhost",this::preview);
        APPS.forEach((id,name)->actions.put(name,()->launch(id)));
        if (!reading && !linked()) {
            actions.put("숫자 단축키 연결 · Layout",this::configure);
            actions.put("개발용 배치 · Preset",this::preset);
        }
        actions.put(linked() ? "배치 파일 연결 해제 · Sync" : "배치 파일 자동 반영 · Sync",this::linkSettings);
        actions.put("클립보드 · Clipboard",()->activity.runAction(5));
        actions.put("실시간 파일 교환 · Exchange",activity.exchange::show);
        actions.put("파일 전송·홈 백업",()->activity.runAction(6));
        actions.put("기기 상태 · 화면·메모리·발열 · Stats",()->activity.runAction(12));
        actions.put("VPN · Android 네트워크 설정",()->{
            try { activity.startActivity(new Intent(android.provider.Settings.ACTION_VPN_SETTINGS)); }
            catch (ActivityNotFoundException | SecurityException missing) { activity.notice("Android 설정에서 VPN을 검색하세요."); }
        });
        for (int i=1;i<=9;i++) {
            int scan=i+1;
            actions.put("Linux 작업공간 "+i,()->activity.shortcut(scan));
        }
        LinearLayout column=new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        EditText search=new EditText(activity);
        search.setHint("앱 또는 작업 검색");
        search.setSingleLine();
        search.setImeOptions(EditorInfo.IME_ACTION_GO);
        column.addView(search,new LinearLayout.LayoutParams(-1,-2));
        ListView list=new ListView(activity);
        ArrayAdapter<String> rows=new ArrayAdapter<>(activity,android.R.layout.simple_list_item_1);
        list.setAdapter(rows);
        column.addView(list,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1));
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("빠른 실행 · F8").setView(column).create();
        rows.addAll(actions.keySet());
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {}
            public void afterTextChanged(Editable s) {
                String term=s.toString().trim().toLowerCase(Locale.ROOT);
                rows.setNotifyOnChange(false);
                rows.clear();
                for (String name:actions.keySet()) if (name.toLowerCase(Locale.ROOT).contains(term)) rows.add(name);
                rows.notifyDataSetChanged();
            }
        });
        list.setOnItemClickListener((parent,v,pos,id)->{
            Runnable action=actions.get(rows.getItem(pos));
            dialog.dismiss();
            action.run();
        });
        search.setOnEditorActionListener((v,id,e)->{
            if (rows.getCount()>0 && (e==null || e.getAction()==KeyEvent.ACTION_DOWN)) list.performItemClick(null,0,0);
            return true;
        });
        dialog.show();
        dialog.getWindow().setLayout(-2,(int)(activity.getResources().getDisplayMetrics().heightPixels*.72));
        search.requestFocus();
    }
}
