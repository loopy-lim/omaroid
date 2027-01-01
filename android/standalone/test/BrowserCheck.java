package org.omaroid.surface;

import android.app.Instrumentation;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.webkit.*;
import android.widget.EditText;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

final class BrowserCheck {
    private static <T extends View> T find(View view,Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) {
                T child=find(group.getChildAt(i),type);
                if (child!=null) return child;
            }
        }
        return null;
    }

    static void project(Instrumentation check,int port) throws Exception {
        Intent launch=new Intent(check.getTargetContext(),BrowserActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        BrowserActivity browser=(BrowserActivity)check.startActivitySync(launch);
        try {
            String url="http://localhost:"+port+"/";
            check.runOnMainSync(()->{
                EditText address=find(browser.getWindow().getDecorView(),EditText.class);
                address.setText(url);
                address.onEditorAction(EditorInfo.IME_ACTION_GO);
            });
            CountDownLatch rendered=new CountDownLatch(1);
            for (int i=0;i<80;i++) {
                check.runOnMainSync(()->{
                    WebView web=find(browser.getWindow().getDecorView(),WebView.class);
                    if (!BrowserActivity.previewUrl(url).equals(web.getUrl())) return;
                    web.evaluateJavascript("document.querySelector('meta[property=\"og:title\"]')?.content.startsWith('omaroidOmaroid') && !!document.querySelector('#root h1')",value->{
                        if ("true".equals(value)) rendered.countDown();
                    });
                });
                if (rendered.await(150,TimeUnit.MILLISECONDS)) return;
            }
            throw new AssertionError("Edited site not rendered");
        } finally { check.runOnMainSync(browser::finish); }
    }

    private static void preview(Instrumentation check,BrowserActivity browser,boolean ipv6) throws Exception {
        try (ServerSocket server=new ServerSocket(0,1,InetAddress.getByName(ipv6 ? "::1" : "127.0.0.1"))) {
            server.setSoTimeout(10000);
            String url="http://"+(ipv6 ? "[::1]" : "localhost")+":"+server.getLocalPort()+"/preview";
            check.runOnMainSync(()->{
                EditText address=find(browser.getWindow().getDecorView(),EditText.class);
                address.setText(url);
                address.onEditorAction(EditorInfo.IME_ACTION_GO);
            });
            try (Socket client=server.accept()) {
                client.setSoTimeout(5000);
                BufferedReader in=new BufferedReader(new InputStreamReader(client.getInputStream(),StandardCharsets.US_ASCII));
                if (!"GET /preview HTTP/1.1".equals(in.readLine())) throw new AssertionError("Preview request");
                String line;
                do {
                    line=in.readLine();
                    if (line==null) throw new EOFException();
                } while (!line.isEmpty());
                String body="<script>document.title='Omaroid preview '+(6*7)</script>";
                String response="HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nCache-Control: no-store\r\nConnection: close\r\nContent-Length: "+body.length()+"\r\n\r\n"+body;
                client.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
            }
            for (int i=0;i<100;i++) {
                FutureTask<Boolean> rendered=new FutureTask<>(()->{
                    WebView web=find(browser.getWindow().getDecorView(),WebView.class);
                    return "Omaroid preview 42".equals(web.getTitle()) && BrowserActivity.previewUrl(url).equals(web.getUrl());
                });
                check.runOnMainSync(rendered);
                if (rendered.get()) return;
                Thread.sleep(100);
            }
            throw new AssertionError("Preview not rendered");
        }
    }

    private static void shortcut(BrowserActivity browser,int code) {
        if (!browser.dispatchKeyEvent(new KeyEvent(0,0,KeyEvent.ACTION_DOWN,code,0,KeyEvent.META_CTRL_ON)))
            throw new AssertionError("Shortcut "+code);
    }

    static void run(Instrumentation check,Bundle result,boolean interactive) throws Exception {
        for (String host : new String[]{"localhost","localhost:80","localhost:18972","localhost:65536","localhost:08080",
                "user@localhost:8080","localhost:8080@example.org","127.1:8080","127.0.0.1.example.org:8080",
                "localhost:8080\\@example.org","localhost:8080%2f.example.org","[::1]:18972","[::2]:8080","[::1]:8080@example.org","example.org:8080"}) {
            if (BrowserActivity.previewUrl("http://"+host+"/")!=null) throw new AssertionError(host);
        }
        String literal="http://127.0.0.1:1024/path?q=1#test";
        if (!literal.equals(BrowserActivity.previewUrl(literal)) || BrowserActivity.allowed(Uri.parse(literal))) throw new AssertionError(literal);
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
                WebView web=find(browser.getWindow().getDecorView(),WebView.class);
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
            preview(check,browser,false);
            result.putBoolean("loopbackPreview",true);
            FutureTask<WebView> second=new FutureTask<>(()->{
                View root=browser.getWindow().getDecorView();
                WebView first=find(root,WebView.class);
                first.requestFocus();
                shortcut(browser,KeyEvent.KEYCODE_T);
                WebView tab=find(root,WebView.class);
                if (tab==first || tab.getUrl()!=null) throw new AssertionError("New tab");
                shortcut(browser,KeyEvent.KEYCODE_TAB);
                if (find(root,WebView.class)!=first || !"Omaroid preview 42".equals(first.getTitle())) throw new AssertionError("Lost first tab");
                shortcut(browser,KeyEvent.KEYCODE_W);
                if (find(root,WebView.class)!=tab) throw new AssertionError("Close tab");
                for (int i=1;i<5;i++) {
                    WebView before=find(root,WebView.class);
                    shortcut(browser,KeyEvent.KEYCODE_T);
                    if (find(root,WebView.class)==before) throw new AssertionError("Tab missing");
                }
                WebView fifth=find(root,WebView.class);
                shortcut(browser,KeyEvent.KEYCODE_T);
                if (find(root,WebView.class)!=fifth) throw new AssertionError("Tab limit");
                return fifth;
            });
            check.runOnMainSync(second);
            second.get();
            result.putBoolean("tabs",true);
            preview(check,browser,true);
            result.putBoolean("ipv6Preview",true);
        } finally { check.runOnMainSync(browser::finish); }
    }
}
