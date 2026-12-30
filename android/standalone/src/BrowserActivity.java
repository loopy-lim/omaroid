package org.omaroid.surface;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.widget.*;
import java.util.*;

public final class BrowserActivity extends Activity {
    private static final int UPLOAD=1;
    private WebView web;
    private EditText address;
    private LinearLayout page;
    private FrameLayout root;
    private ValueCallback<Uri[]> upload;
    private WebChromeClient.CustomViewCallback fullscreen;
    private View video;
    private AlertDialog download;

    static boolean allowed(Uri uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost()!=null && !uri.getHost().isEmpty()
                && uri.getUserInfo()==null && !uri.toString().contains("\\");
    }

    static void configure(WebView web, EditText address) {
        WebSettings prefs=web.getSettings();
        prefs.setAllowFileAccess(false);
        prefs.setAllowContentAccess(false);
        prefs.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        prefs.setJavaScriptEnabled(true);
        prefs.setDomStorageEnabled(true);
        prefs.setSupportMultipleWindows(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !allowed(request.getUrl());
            }
            @Override public void doUpdateVisitedHistory(WebView view,String url,boolean reload) {
                if (allowed(Uri.parse(url))) address.setText(url);
            }
        });
    }

    private void notice(String text) { Toast.makeText(this,text,Toast.LENGTH_LONG).show(); }

    private void offerDownload(String url,String agent,String disposition,String mime,long size) {
        Uri uri=Uri.parse(url);
        if (!allowed(uri)) { notice("HTTPS 파일 링크만 다운로드할 수 있습니다."); return; }
        if (download!=null && download.isShowing()) return;
        String name=URLUtil.guessFileName(url,disposition,mime).replaceAll("[\\p{Cc}\\p{Cf}/\\\\]","_");
        if (name.isEmpty() || name.startsWith(".") || name.length()>150) name="download.bin";
        String filename=name;
        download=new AlertDialog.Builder(this).setTitle("Android 다운로드 폴더에 저장할까요?")
                .setMessage(uri.getHost()+"\n"+filename+(size>0 ? " · "+android.text.format.Formatter.formatFileSize(this,size) : "")+"\n로그인이 필요한 링크는 지원하지 않습니다.")
                .setNegativeButton("취소",null).setPositiveButton("다운로드",(dialog,which)->{
                    try {
                        DownloadManager.Request request=new DownloadManager.Request(uri)
                                .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS,filename)
                                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                        getSystemService(DownloadManager.class).enqueue(request);
                        notice("Android에 다운로드를 요청했습니다.");
                    } catch (RuntimeException failure) { notice("다운로드를 시작하지 못했습니다."); }
                }).show();
    }

    private final class Chrome extends WebChromeClient {
        @Override public boolean onShowFileChooser(WebView view,ValueCallback<Uri[]> callback,FileChooserParams params) {
            if (upload!=null || (params.getMode()!=FileChooserParams.MODE_OPEN && params.getMode()!=FileChooserParams.MODE_OPEN_MULTIPLE)) {
                callback.onReceiveValue(null);
                return true;
            }
            Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,params.getMode()==FileChooserParams.MODE_OPEN_MULTIPLE);
            String[] types=Arrays.stream(params.getAcceptTypes()).filter(t->t!=null && t.matches("[\\w.+-]+/[\\w.+*-]+")).toArray(String[]::new);
            if (types.length>0) intent.putExtra(Intent.EXTRA_MIME_TYPES,types);
            android.content.pm.ResolveInfo picker=getPackageManager().resolveActivity(intent,PackageManager.MATCH_SYSTEM_ONLY);
            if (picker==null) { callback.onReceiveValue(null); notice("Android 파일 선택기를 열 수 없습니다."); return true; }
            intent.setClassName(picker.activityInfo.packageName,picker.activityInfo.name);
            upload=callback;
            try { startActivityForResult(intent,UPLOAD); }
            catch (ActivityNotFoundException | SecurityException failure) { finishUpload(null); notice("파일을 열 수 없습니다."); }
            return true;
        }

        @Override public void onShowCustomView(View view,CustomViewCallback callback) {
            if (fullscreen!=null) { callback.onCustomViewHidden(); return; }
            fullscreen=callback;
            video=view;
            page.setVisibility(View.GONE);
            root.addView(view,new FrameLayout.LayoutParams(-1,-1));
            getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
        }

        @Override public void onHideCustomView() { exitFullscreen(); }
    }

    private void exitFullscreen() {
        if (fullscreen==null) return;
        WebChromeClient.CustomViewCallback callback=fullscreen;
        fullscreen=null;
        root.removeView(video);
        video=null;
        page.setVisibility(View.VISIBLE);
        getWindow().getInsetsController().show(WindowInsets.Type.navigationBars());
        callback.onCustomViewHidden();
    }

    private void finishUpload(Uri[] selection) {
        ValueCallback<Uri[]> callback=upload;
        upload=null;
        if (callback!=null) callback.onReceiveValue(selection);
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request!=UPLOAD || upload==null) return;
        Set<Uri> files=new LinkedHashSet<>();
        if (result==RESULT_OK && data!=null) {
            if (data.getData()!=null) files.add(data.getData());
            ClipData clip=data.getClipData();
            if (clip!=null) for (int i=0;i<clip.getItemCount();i++) files.add(clip.getItemAt(i).getUri());
        }
        files.removeIf(uri->uri==null || !"content".equals(uri.getScheme()) || uri.getAuthority()==null);
        finishUpload(files.isEmpty() ? null : files.toArray(new Uri[0]));
    }

    private void go() {
        String text=address.getText().toString().trim();
        Uri uri=Uri.parse(text.contains("://") ? text : "https://"+text);
        if (!allowed(uri)) { address.setError("HTTPS 주소를 입력하세요."); return; }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(address.getWindowToken(),0);
        web.requestFocus();
        web.loadUrl(uri.toString());
    }

    private void button(LinearLayout bar,String name,View.OnClickListener click) {
        Button button=new Button(this);
        button.setText(name);
        button.setOnClickListener(click);
        bar.addView(button);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        root=new FrameLayout(this);
        page=new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.navigationBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            return insets;
        });
        root.addView(page);
        LinearLayout bar=new LinearLayout(this);
        button(bar,"데스크톱",v->finish());
        address=new EditText(this);
        address.setSingleLine();
        address.setHint("HTTPS 주소 입력");
        address.setSelectAllOnFocus(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        bar.addView(address,new LinearLayout.LayoutParams(0,-2,1));
        button(bar,"이동",v->go());
        button(bar,"새로고침",v->web.reload());
        page.addView(bar);
        web=new WebView(this);
        configure(web,address);
        web.setWebChromeClient(new Chrome());
        web.setDownloadListener(this::offerDownload);
        page.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        address.setOnEditorActionListener((v,id,event)->{ go(); return true; });
        setContentView(root);
        address.requestFocus();
    }

    @Override public void onBackPressed() {
        if (fullscreen!=null) exitFullscreen();
        else if (web.canGoBack()) web.goBack();
        else finish();
    }

    @Override public void onDestroy() {
        finishUpload(null);
        if (download!=null) download.dismiss();
        exitFullscreen();
        page.removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
