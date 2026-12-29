package org.omaroid.surface;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.widget.*;

public final class BrowserActivity extends Activity {
    private WebView web;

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

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout page=new LinearLayout(this), bar=new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        Button desktop=new Button(this);
        desktop.setText("데스크톱");
        desktop.setOnClickListener(v->finish());
        bar.addView(desktop);
        EditText address=new EditText(this);
        address.setSingleLine();
        address.setHint("HTTPS 주소 입력");
        address.setSelectAllOnFocus(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        bar.addView(address,new LinearLayout.LayoutParams(0,-2,1));
        page.addView(bar);
        web=new WebView(this);
        configure(web,address);
        page.addView(web,new LinearLayout.LayoutParams(-1,0,1));
        address.setOnEditorActionListener((v,id,event)->{
            String text=address.getText().toString().trim();
            Uri uri=Uri.parse(text.contains("://") ? text : "https://"+text);
            if (!allowed(uri)) { address.setError("HTTPS 주소를 입력하세요."); return true; }
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(address.getWindowToken(),0);
            web.requestFocus();
            web.loadUrl(uri.toString());
            return true;
        });
        setContentView(page);
        address.requestFocus();
    }

    @Override public void onBackPressed() { if (web.canGoBack()) web.goBack(); else finish(); }
    @Override public void onDestroy() {
        ((android.view.ViewGroup)web.getParent()).removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
