package org.omaroid.surface;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.system.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

final class Exchange {
    static final int RECEIVE=701,SEND=702;
    private static final int LIMIT=256*1024*1024;
    private final SoloActivity activity;
    private boolean busy;
    private String selected;

    Exchange(SoloActivity activity) { this.activity=activity; }

    private Path root() throws Exception {
        return ImageStore.directory(activity.getFilesDir(),"exchange").toPath();
    }

    static boolean safe(String name) {
        return name!=null && !name.isEmpty() && !name.startsWith(".") && name.length()<=120
                && !name.matches("(?s).*[\\p{Cc}\\p{Cf}/\\\\].*");
    }

    void show() {
        if (busy) { activity.notice("파일 전송 중입니다."); return; }
        ArrayList<String> names=new ArrayList<>();
        try (DirectoryStream<Path> entries=Files.newDirectoryStream(root())) {
            for (Path entry:entries) {
                String name=entry.getFileName().toString();
                if (safe(name) && Files.isRegularFile(entry,LinkOption.NOFOLLOW_LINKS)) names.add(name);
                if (names.size()==100) break;
            }
        } catch (Exception failure) { activity.notice("교환 폴더를 열 수 없습니다."); return; }
        Collections.sort(names);
        names.add(0,"＋ Android에서 파일 가져오기");
        new AlertDialog.Builder(activity).setTitle("/mnt/exchange · 내보낼 파일 선택 (최대 100개)")
                .setItems(names.toArray(new String[0]),(d,i)->pick(i==0 ? null : names.get(i)))
                .setNegativeButton("닫기",null).show();
    }

    private void pick(String name) {
        Intent intent=new Intent(name==null ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(name==null ? "*/*" : "application/octet-stream");
        if (name!=null) intent.putExtra(Intent.EXTRA_TITLE,name);
        ResolveInfo handler=activity.getPackageManager().resolveActivity(intent,PackageManager.MATCH_SYSTEM_ONLY);
        if (handler==null) { activity.notice("시스템 파일 선택기를 찾을 수 없습니다."); return; }
        intent.setClassName(handler.activityInfo.packageName,handler.activityInfo.name);
        selected=name;
        try { activity.startActivityForResult(intent,name==null ? RECEIVE : SEND); }
        catch (ActivityNotFoundException | SecurityException e) { activity.notice("파일을 선택할 수 없습니다."); }
    }

    private static void copy(InputStream in,OutputStream out) throws IOException {
        byte[] buffer=new byte[65536];
        int remaining=LIMIT;
        for (int n;(n=in.read(buffer))!=-1;) {
            remaining-=n;
            if (remaining<0) throw new IOException("Too large");
            out.write(buffer,0,n);
        }
    }

    private static native boolean publish(byte[] from,byte[] to);

    static void receive(Path root,String name,InputStream in) throws IOException {
        if (!safe(name)) throw new IOException("Invalid name");
        Path temp=Files.createTempFile(root.getParent(),".incoming-",".part");
        try {
            try (OutputStream out=Files.newOutputStream(temp)) { copy(in,out); }
            if (!publish(temp.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    root.resolve(name).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                throw new IOException("Cannot publish file");
        } finally { Files.deleteIfExists(temp); }
    }

    static InputStream open(Path root,String name) throws Exception {
        if (!safe(name)) throw new IOException("Invalid name");
        FileDescriptor fd=Os.open(root.resolve(name).toString(),OsConstants.O_RDONLY|OsConstants.O_NOFOLLOW|OsConstants.O_NONBLOCK|OsConstants.O_CLOEXEC,0);
        try {
            StructStat st=Os.fstat(fd);
            if (!OsConstants.S_ISREG(st.st_mode) || st.st_nlink!=1 || st.st_size>LIMIT) throw new IOException("Not a single file");
            return new android.os.ParcelFileDescriptor.AutoCloseInputStream(android.os.ParcelFileDescriptor.dup(fd));
        } finally { Os.close(fd); }
    }

    void result(int request,Uri uri) {
        if (busy || uri==null || !"content".equals(uri.getScheme())) return;
        String name=selected;
        selected=null;
        if (request==SEND && name==null) return;
        busy=true;
        new Thread(()->{
            ContentResolver resolver=activity.getContentResolver();
            String message;
            try {
                if (request==RECEIVE) {
                    String file="import-"+UUID.randomUUID().toString().substring(0,8);
                    try (android.database.Cursor cursor=resolver.query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)) {
                        if (cursor!=null && cursor.moveToFirst() && safe(cursor.getString(0)) && cursor.getString(0).length()<=75) file+="-"+cursor.getString(0);
                    }
                    try (InputStream in=resolver.openInputStream(uri)) { receive(root(),file,in); }
                    message="가져옴: /mnt/exchange/"+file;
                } else {
                    try (InputStream in=open(root(),name); OutputStream out=resolver.openOutputStream(uri,"wt")) { copy(in,out); }
                    message="내보냄: "+name;
                }
            } catch (Exception failure) { message="전송 실패 · 256 MiB 이하의 일반 파일인지 확인하세요. 일부만 저장됐을 수 있습니다."; }
            String status=message;
            activity.runOnUiThread(()->{ busy=false; if (!activity.isDestroyed()) activity.notice(status); });
        },"Omaroid exchange").start();
    }
}
