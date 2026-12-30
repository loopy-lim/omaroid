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
import java.util.regex.*;

public final class BrowserActivity extends Activity {
    private static final int UPLOAD=1;
    private static final Pattern LOCAL=Pattern.compile("http://(?:localhost|127\\.0\\.0\\.1|\\[::1\\]):([1-9][0-9]{3,4})(?=[/?#]|$)");
    private String preview;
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

    static String previewUrl(String text) {
        Matcher match=LOCAL.matcher(text);
        if (!match.lookingAt() || text.contains("\\") || text.chars().anyMatch(Character::isISOControl)) return null;
        int port=Integer.parseInt(match.group(1));
        if (port<1024 || port>65535 || port==18972) return null;
        String host=text.startsWith("http://[::1]:") ? "[::1]" : "127.0.0.1";
        return "http://"+host+":"+port+text.substring(match.end());
    }

    static void configure(WebView web, EditText address) {
        configure(web,address,null);
    }

    private static void configure(WebView web,EditText address,String origin) {
        WebSettings prefs=web.getSettings();
        prefs.setAllowFileAccess(false);
        prefs.setAllowContentAccess(false);
        prefs.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        prefs.setJavaScriptEnabled(true);
        prefs.setDomStorageEnabled(true);
        prefs.setSupportMultipleWindows(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setWebViewClient(new WebViewClient() {
            private boolean accepts(Uri uri) {
                if (origin==null) return allowed(uri);
                return "http".equals(uri.getScheme()) && origin.equals(uri.getEncodedAuthority());
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !accepts(request.getUrl());
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request) {
                Uri uri=request.getUrl();
                if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) && !accepts(uri))
                    return new WebResourceResponse("text/plain","UTF-8",403,"Forbidden",Collections.emptyMap(),null);
                return null;
            }
            @Override public void doUpdateVisitedHistory(WebView view,String url,boolean reload) {
                if (accepts(Uri.parse(url))) address.setText(url);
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

    private void go(boolean external) {
        String text=address.getText().toString().trim();
        String local=previewUrl(text);
        Uri uri=Uri.parse(local!=null ? local : text.contains("://") ? text : "https://"+text);
        if (local==null && !allowed(uri)) { address.setError("HTTPS 또는 http://localhost:포트 주소를 입력하세요."); return; }
        if (external) {
            Intent intent=new Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE);
            try { startActivity(Intent.createChooser(intent,"Android 브라우저로 열기")); }
            catch (ActivityNotFoundException e) { address.setError("설치된 브라우저가 없습니다."); }
            return;
        }
        String origin=local==null ? null : uri.getEncodedAuthority();
        if (!Objects.equals(origin,preview)) {
            page.removeView(web);
            web.destroy();
            openBrowser(origin);
        }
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
        address.setHint("HTTPS 또는 http://localhost:포트");
        address.setSelectAllOnFocus(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        bar.addView(address,new LinearLayout.LayoutParams(0,-2,1));
        button(bar,"이동",v->go(false));
        button(bar,"다른 앱",v->go(true));
        button(bar,"새로고침",v->web.reload());
        page.addView(bar);
        openBrowser(null);
        address.setOnEditorActionListener((v,id,event)->{ go(false); return true; });
        setContentView(root);
        address.requestFocus();
    }

    private void openBrowser(String origin) {
        preview=origin;
        web=new WebView(this);
        configure(web,address,origin);
        web.setWebChromeClient(new Chrome());
        web.setDownloadListener(this::offerDownload);
        page.addView(web,new LinearLayout.LayoutParams(-1,0,1));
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
