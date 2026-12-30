package org.omaroid.surface;

import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.webkit.*;
import java.util.concurrent.*;

final class BrowserCheck {
    private static WebView find(View view) {
        if (view instanceof WebView) return (WebView)view;
        if (view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) {
                WebView child=find(group.getChildAt(i));
                if (child!=null) return child;
            }
        }
        return null;
    }

    static void run(Instrumentation check,Bundle result,boolean interactive) throws Exception {
        for (String address : new String[]{"file:///tmp/test","content://docs/item","http://localhost/","javascript:alert(1)","https://user@example.org","https://evil\\@example.org"}) {
            if (BrowserActivity.allowed(Uri.parse(address))) throw new AssertionError(address);
        }
        if (!BrowserActivity.allowed(Uri.parse("https://example.org/"))) throw new AssertionError("HTTPS blocked");
        Context context=check.getTargetContext();
        Intent intent=new Intent(context,BrowserActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        BrowserActivity browser=(BrowserActivity)check.startActivitySync(intent);
        try {
            CountDownLatch hidden=new CountDownLatch(1);
            FutureTask<WebView> exercise=new FutureTask<>(()->{
                WebView web=find(browser.getWindow().getDecorView());
                View page=(View)web.getParent();
                if (web.getSettings().getAllowFileAccess() || web.getSettings().getAllowContentAccess()) throw new AssertionError("Local browsing");
                WebChromeClient chrome=web.getWebChromeClient();
                View custom=new View(browser);
                chrome.onShowCustomView(custom,hidden::countDown);
                if (custom.getParent()==null || page.getVisibility()!=View.GONE) throw new AssertionError("Fullscreen");
                browser.onBackPressed();
                if (custom.getParent()!=null || page.getVisibility()!=View.VISIBLE) throw new AssertionError("Fullscreen exit");
                if (interactive) web.loadDataWithBaseURL("https://omaroid.invalid/","<meta name=viewport content='width=device-width'><style>body,input,button{font:28px sans-serif;margin:24px}</style>"
                        +"<input type=file multiple onchange='this.files[0].text().then(t=>out.textContent=this.files.length+\" files: \"+t.length)'><p id=out>Choose files</p>"
                        +"<button onclick='document.documentElement.requestFullscreen()'>Fullscreen</button>"
                        +"<a href='https://github.com/loopy-lim/omaroid/releases/download/v0.1.4/SHA256SUMS'>Download test</a>"
                        +"<button onclick='document.title=\"done\"'>Done</button>","text/html","UTF-8",null);
                return web;
            });
            check.runOnMainSync(exercise);
            WebView web=exercise.get();
            if (!hidden.await(4,TimeUnit.SECONDS)) throw new AssertionError("Fullscreen callback");
            result.putBoolean("fullscreenBack",true);
            if (interactive) {
                for (int i=0;i<900;i++) {
                    String[] title={null};
                    check.runOnMainSync(()->title[0]=web.getTitle());
                    if ("done".equals(title[0])) return;
                    Thread.sleep(500);
                }
                throw new AssertionError("Browser test timeout");
            }
        } finally { check.runOnMainSync(browser::finish); }
    }
}
