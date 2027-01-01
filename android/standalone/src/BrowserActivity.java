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
    private static final int MAX_TABS=5;
    private final List<Tab> tabs=new ArrayList<>();
    private Tab current;
    private static final class Tab {
        String origin;
        LinearLayout page;
        EditText address;
        WebView web;
        Button switcher;
    }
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
        private final WebView owner=web;
        @Override public boolean onShowFileChooser(WebView view,ValueCallback<Uri[]> callback,FileChooserParams params) {
            if (view!=web || upload!=null || (params.getMode()!=FileChooserParams.MODE_OPEN && params.getMode()!=FileChooserParams.MODE_OPEN_MULTIPLE)) {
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
            if (owner!=web || fullscreen!=null) { callback.onCustomViewHidden(); return; }
            fullscreen=callback;
            video=view;
            page.setVisibility(View.GONE);
            root.addView(view,new FrameLayout.LayoutParams(-1,-1));
            getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
        }

        @Override public void onHideCustomView() { if (owner==web) exitFullscreen(); }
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
        if (!Objects.equals(origin,current.origin)) {
            page.removeView(web);
            web.destroy();
            openBrowser(origin);
        }
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(address.getWindowToken(),0);
        web.requestFocus();
        web.loadUrl(uri.toString());
    }

    private Button button(LinearLayout bar,String name,View.OnClickListener click) {
        Button button=new Button(this);
        button.setText(name);
        button.setOnClickListener(click);
        bar.addView(button);
        return button;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        root=new FrameLayout(this);
        setContentView(root);
        addTab();
        String target=getIntent().getStringExtra("previewUrl");
        if (target!=null && previewUrl(target)!=null) {
            address.setText(target);
            go(false);
        }
    }

    private void leave() {
        if (current==null) return;
        root.removeView(page);
        web.onPause();
    }

    private void updateTabs() {
        current.switcher.setText("탭 "+(tabs.indexOf(current)+1)+"/"+tabs.size());
    }

    private void select(Tab tab) {
        if (tab==current) return;
        leave();
        current=tab;
        page=tab.page;
        address=tab.address;
        web=tab.web;
        root.addView(page);
        web.onResume();
        updateTabs();
    }

    private void tabMenu() {
        List<String> choices=new ArrayList<>();
        for (Tab tab:tabs) {
            String url=tab.web.getUrl();
            String host=url==null ? null : Uri.parse(url).getEncodedAuthority();
            choices.add((tab==current ? "✓ " : "")+(tabs.indexOf(tab)+1)+" · "+(host==null ? "새 탭" : host));
        }
        choices.add("＋ 새 탭");
        choices.add("현재 탭 닫기");
        new AlertDialog.Builder(this).setItems(choices.toArray(new String[0]),(d,i)->{
            if (i<tabs.size()) select(tabs.get(i));
            else if (i==tabs.size()) addTab();
            else closeTab();
        }).show();
    }

    private void closeTab() {
        if (tabs.size()==1) { finish(); return; }
        int index=tabs.indexOf(current);
        Tab old=tabs.remove(index);
        select(tabs.get(Math.min(index,tabs.size()-1)));
        old.page.removeView(old.web);
        old.web.destroy();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code=event.getKeyCode();
        if (fullscreen==null && upload==null && event.getAction()==KeyEvent.ACTION_DOWN && event.getRepeatCount()==0
                && (event.isCtrlPressed() || event.isMetaPressed()) && !event.isAltPressed()) {
            if (code==KeyEvent.KEYCODE_T) { addTab(); return true; }
            if (code==KeyEvent.KEYCODE_W) { closeTab(); return true; }
            if (code==KeyEvent.KEYCODE_L) { address.requestFocus(); address.selectAll(); return true; }
            if (code==KeyEvent.KEYCODE_TAB) {
                select(tabs.get(Math.floorMod(tabs.indexOf(current)+(event.isShiftPressed() ? -1 : 1),tabs.size())));
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void addTab() {
        if (tabs.size()>=MAX_TABS) { notice("최대 5개까지 열 수 있습니다."); return; }
        leave();
        current=new Tab();
        tabs.add(current);
        current.page=page=new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.navigationBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
            return insets;
        });
        root.addView(page);
        LinearLayout bar=new LinearLayout(this);
        button(bar,"데스크톱",v->finish());
        current.switcher=button(bar,"탭",v->tabMenu());
        updateTabs();
        current.address=address=new EditText(this);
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
        address.requestFocus();
    }

    private void openBrowser(String origin) {
        current.origin=origin;
        current.web=web=new WebView(this);
        configure(web,address,origin);
        web.setWebChromeClient(new Chrome());
        WebView owner=web;
        web.setDownloadListener((url,agent,disposition,mime,size)->{
            if (owner==web) offerDownload(url,agent,disposition,mime,size);
        });
        page.addView(web,new LinearLayout.LayoutParams(-1,0,1));
    }

    @Override public void onBackPressed() {
        if (fullscreen!=null) exitFullscreen();
        else if (web.canGoBack()) web.goBack();
        else closeTab();
    }

    @Override public void onDestroy() {
        finishUpload(null);
        if (download!=null) download.dismiss();
        exitFullscreen();
        for (Tab tab:tabs) {
            tab.page.removeView(tab.web);
            tab.web.destroy();
        }
        tabs.clear();
        super.onDestroy();
    }
}
