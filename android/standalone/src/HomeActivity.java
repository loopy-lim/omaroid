package org.omaroid.surface;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.FileAlreadyExistsException;
import java.util.*;

public final class HomeActivity extends Activity {
    private static final int IMPORT=1,EXPORT=2,BACKUP=3,RESTORE=4;
    private String folder="",selected;
    private LinearLayout actions;
    private TextView location,status;
    private ListView list;
    private Thread worker;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state!=null) {
            folder=state.getString("folder","");
            selected=state.getString("selected");
        }
        LinearLayout page=new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xff141b22);
        int pad=(int)(16*getResources().getDisplayMetrics().density);
        page.setOnApplyWindowInsetsListener((view,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(pad+bars.left,pad+bars.top,pad+bars.right,pad+bars.bottom);
            return insets;
        });
        actions=new LinearLayout(this);
        page.addView(actions);
        button("가져오기…",v->pick(IMPORT));
        button("홈 백업…",v->new AlertDialog.Builder(this).setTitle("홈을 ZIP으로 백업할까요?")
                .setMessage("숨김 파일과 SSH 키도 암호화 없이 저장됩니다. 신뢰하는 위치를 선택하세요. 링크, 소켓, 지원하지 않는 이름은 제외합니다.")
                .setPositiveButton("저장 위치 선택",(d,n)->pick(BACKUP)).setNegativeButton("취소",null).show());
        button("복원…",v->new AlertDialog.Builder(this).setTitle("홈 백업 복원")
                .setMessage("Omaroid 백업을 홈 아래 새 폴더에 풉니다. 현재 파일과 설정은 바뀌지 않습니다.")
                .setPositiveButton("백업 선택",(d,n)->pick(RESTORE)).setNegativeButton("취소",null).show());
        button("데스크톱 시작",v->{ startActivity(new Intent(this,SoloActivity.class)); finish(); });
        location=new TextView(this);
        location.setTextColor(0xff92edc7);
        location.setTextSize(19);
        location.setPadding(pad,0,pad,0);
        page.addView(location);
        status=new TextView(this);
        status.setPadding(pad,pad/2,pad,pad/2);
        status.setTextColor(0xffe5edf4);
        page.addView(status);
        list=new ListView(this);
        page.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);
    }

    @Override protected void onResume() {
        super.onResume();
        if (list.getAdapter()==null && worker==null) refresh(0,null);
    }

    private void button(String title,View.OnClickListener click) {
        Button button=new Button(this);
        button.setText(title);
        button.setOnClickListener(click);
        actions.addView(button,new LinearLayout.LayoutParams(0,-2,1));
    }

    private void pick(int task) {
        boolean save=task==BACKUP || task==EXPORT;
        Intent intent=new Intent(save ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(task==BACKUP || task==RESTORE ? "application/zip" : "*/*");
        if (save) intent.putExtra(Intent.EXTRA_TITLE,task==BACKUP ? "Omaroid-home.zip" : selected);
        try { startActivityForResult(intent,task); }
        catch (ActivityNotFoundException e) { status.setText("Android 파일 선택기를 열 수 없습니다."); }
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (result!=RESULT_OK || data==null) return;
        Uri uri=data.getData();
        if (uri==null || !"content".equals(uri.getScheme())) { status.setText("파일을 열 수 없습니다."); return; }
        refresh(request,uri);
    }

    private String transfer(HomeFiles files,int task,Uri uri) throws IOException {
        ContentResolver resolver=getContentResolver();
        if (task==IMPORT || task==RESTORE) {
            try (InputStream in=resolver.openInputStream(uri)) {
                if (in==null) throw new IOException("Missing input");
                if (task==RESTORE) return "복원 완료: ~/"+files.restore(in);
                String name;
                try (Cursor cursor=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
                    if (cursor==null || !cursor.moveToFirst()) throw new IOException("Missing filename");
                    name=cursor.getString(0);
                }
                if (name!=null && name.startsWith(".")) return "숨김 파일은 이름을 바꾼 뒤 가져오세요.";
                files.receive(folder,name,in);
                return "가져오기 완료: "+name;
            }
        }
        if (task==EXPORT || task==BACKUP) {
            try (OutputStream out=resolver.openOutputStream(uri,"wt")) {
                if (out==null) throw new IOException("Missing output");
                if (task==BACKUP) return "홈 백업 완료 · 링크와 지원하지 않는 항목 "+files.backup(out)+"개 제외";
                files.send(folder,selected,out);
                return "내보내기 완료: "+selected;
            }
        }
        return "파일을 누르면 Android로 내보냅니다. 가져온 파일은 현재 폴더에 저장됩니다.";
    }

    private void refresh(int task,Uri uri) {
        if (worker!=null) return;
        location.setText("Linux 홈   ~/"+folder);
        status.setText(task==0 ? "폴더를 여는 중…" : "파일 처리 중… 완료될 때까지 기다려 주세요.");
        for (int i=0;i<actions.getChildCount();i++) actions.getChildAt(i).setEnabled(false);
        list.setEnabled(false);
        worker=new Thread(()->{
            String message;
            List<String> names=new ArrayList<>();
            try (HomeFiles files=new HomeFiles(getFilesDir().toPath())) {
                names=files.list(folder);
                message=transfer(files,task,uri);
                if (task==IMPORT || task==RESTORE) names=files.list(folder);
            } catch (FileAlreadyExistsException e) {
                message="같은 이름이 있어 덮어쓰지 않았습니다. 다른 이름이나 폴더를 선택하세요.";
            } catch (IOException | RuntimeException e) {
                message=task==RESTORE ? "복원 실패 · Omaroid 백업 파일과 여유 공간을 확인하세요."
                        : "파일 처리 실패 · 데스크톱 종료 여부, 권한과 여유 공간을 확인하세요.";
            }
            if (!folder.isEmpty()) names.add(0,"../");
            String notice=message;
            List<String> items=names;
            runOnUiThread(()->{
                if (isDestroyed() || isFinishing()) return;
                worker=null;
                status.setText(notice);
                for (int i=0;i<actions.getChildCount();i++) actions.getChildAt(i).setEnabled(true);
                list.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,items));
                list.setEnabled(true);
                list.setOnItemClickListener((parent,view,index,id)->{
                    String name=items.get(index);
                    if (name.equals("../")) up();
                    else if (name.endsWith("/")) {
                        folder=(folder.isEmpty() ? "" : folder+"/")+name.substring(0,name.length()-1);
                        refresh(0,null);
                    } else { selected=name; pick(EXPORT); }
                });
            });
        },"HomeFiles");
        worker.start();
    }

    private void up() {
        folder=folder.substring(0,Math.max(0,folder.lastIndexOf('/')));
        refresh(0,null);
    }

    @Override public void onBackPressed() {
        if (worker!=null) return;
        if (folder.isEmpty()) finish(); else up();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("folder",folder);
        state.putString("selected",selected);
    }

    @Override protected void onDestroy() {
        if (worker!=null) worker.interrupt();
        super.onDestroy();
    }
}
