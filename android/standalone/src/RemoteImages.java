package org.omaroid.surface;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.function.BooleanSupplier;

final class RemoteImages {
    static final String LITE="org.omaroid.desktop.lite";
    private static final String RELEASES="https://github.com/loopy-lim/omaroid/releases/";
    static final String GITHUB=RELEASES+"latest/download/";
    static final String LOCAL="http://127.0.0.1:18972/";
    static final String[] PARTS={"arch","surface","tools"};
    private final SharedPreferences settings;
    private final File cache;
    private final ImageStore.Progress progress;
    private final BooleanSupplier cancelled;
    private final String origin;
    private final PublicKey key;
    final boolean requested,tools,editor,repair;
    private Catalog catalog, installed;
    private final List<Path> upstream=new ArrayList<>();

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("channel",Context.MODE_PRIVATE);
    }

    static void useBase(SharedPreferences prefs) {
        prefs.edit().putString("url",prefs.getString("activeUrl",GITHUB)).remove("update").remove("repair")
                .putBoolean("activeTools",false).putBoolean("activeEditor",false)
                .putBoolean("tools",false).putBoolean("editor",false).apply();
    }

    static String endpoint(String value) {
        URI uri=URI.create(value.trim());
        if (LOCAL.equals(uri.toString())) return LOCAL;
        if (!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getFragment()!=null
                || uri.getQuery()!=null || uri.getPort()==0 || uri.getPort()>65535) throw new IllegalArgumentException("HTTPS address required");
        String url=uri.toASCIIString();
        return url.endsWith("/") ? url : url+"/";
    }

    static final class Catalog {
        final String signed,tag,digest;
        final int number;
        final Map<String,String> pins=new HashMap<>();
        final Map<String,Long> sizes=new HashMap<>();

        Catalog(String envelope,PublicKey key) throws GeneralSecurityException {
            signed=envelope;
            String[] lines=signed.split("\n",-1);
            if (lines.length!=7 || !lines[6].isEmpty() || !lines[1].matches("omaroid-linux-arm64-(v1|v2 v[0-9]+[.][0-9]+[.][0-9]+)") || !lines[2].matches("[1-9][0-9]{0,8}"))
                throw new SignatureException("Invalid channel");
            Signature verifier=Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key);
            verifier.update(signed.substring(lines[0].length()+1).getBytes(StandardCharsets.US_ASCII));
            if (!verifier.verify(Base64.getDecoder().decode(lines[0]))) throw new SignatureException("Channel signature");
            tag=lines[1].contains(" ") ? lines[1].split(" ")[1] : null;
            digest=ImageStore.hex(MessageDigest.getInstance("SHA-256").digest(signed.getBytes(StandardCharsets.US_ASCII)));
            number=Integer.parseInt(lines[2]);
            for (int i=0;i<PARTS.length;i++) {
                String name=PARTS[i], row=lines[i+3];
                if (!row.matches(name+" [0-9a-f]{64} [1-9][0-9]{0,5} [1-9][0-9]{0,9} [1-9][0-9]{0,9}")) throw new SignatureException(name);
                int last=row.lastIndexOf(' ');
                long bytes=Long.parseLong(row.substring(last+1));
                if (bytes>2000000000L) throw new SignatureException("Oversized layer");
                pins.put(name,row.substring(name.length()+1,last));
                sizes.put(name,bytes);
            }
        }

        void follows(Catalog old) throws SignatureException {
            if (number<old.number || (number==old.number && !signed.equals(old.signed))) throw new SignatureException("Version conflict");
        }
    }

    static String active(SharedPreferences prefs) {
        String value=prefs.getString("active",null);
        if (value==null) return null;
        if (value.startsWith("v1:")) return new String(Base64.getDecoder().decode(value.substring(3)),StandardCharsets.US_ASCII);
        return value.trim()+"\n";
    }

    RemoteImages(Context context,ImageStore.Progress progress,BooleanSupplier cancelled) throws Exception {
        this.progress=progress;
        this.cancelled=cancelled;
        settings=preferences(context);
        cache=ImageStore.directory(context.getFilesDir(),"downloads");
        int floor=settings.getInt("floor",0);
        boolean initial=!settings.contains("active") && floor==0;
        requested=settings.getBoolean("update",false) || initial;
        repair=requested && settings.getBoolean("repair",false);
        origin=endpoint(settings.getString(requested ? "url" : "activeUrl",GITHUB));
        tools=settings.getBoolean(requested ? "tools" : "activeTools",false);
        editor=settings.getBoolean(requested ? "editor" : "activeEditor",false);
        try (InputStream input=context.getAssets().open("channel.der")) {
            key=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(small(input)));
        }
        if (!initial) {
            try {
                String saved=active(settings);
                if (saved==null) throw new SignatureException("Missing channel");
                Catalog previous=new Catalog(saved,key);
                checkFloor(previous,floor);
                installed=catalog=previous;
            } catch (GeneralSecurityException | IllegalArgumentException invalid) {
                if (!repair || floor==0) throw invalid;
            }
        }
        if (requested) {
            if (!initial && !settings.edit().putBoolean("update",false).remove("repair").commit()) throw new IOException("Update state");
            if (repair && installed!=null) return;
            progress.update("channel",0);
            HttpURLConnection http=open(origin+"channel.txt",0);
            try (InputStream in=http.getInputStream()) {
                Catalog next=new Catalog(new String(small(in),StandardCharsets.US_ASCII),key);
                if (GITHUB.equals(origin) && next.tag==null) throw new SignatureException("Expected a tagged release");
                checkFloor(next,floor);
                if (installed!=null) next.follows(installed);
                catalog=next;
            } finally { http.disconnect(); }
        }
    }

    private void checkFloor(Catalog candidate,int floor) throws SignatureException {
        if (candidate.number<floor || (candidate.number==floor && !candidate.digest.equals(settings.getString("floorDigest",""))))
            throw new SignatureException("Version conflict");
    }

    boolean changed(String part) {
        return installed!=null && !pin(part).equals(installed.pins.get(part));
    }

    private String layerOrigin() {
        return GITHUB.equals(origin) && catalog.tag!=null ? RELEASES+"download/"+catalog.tag+"/" : origin;
    }

    void activate() throws IOException {
        if (requested && !settings.edit().putString("active","v1:"+Base64.getEncoder().encodeToString(catalog.signed.getBytes(StandardCharsets.US_ASCII))).putString("activeUrl",origin)
                .putInt("floor",catalog.number).putString("floorDigest",catalog.digest)
                .putBoolean("activeTools",tools).putBoolean("activeEditor",editor).putBoolean("update",false).remove("repair").commit()) throw new IOException("Cannot activate image");
    }

    private static byte[] small(InputStream input) throws IOException {
        ByteArrayOutputStream result=new ByteArrayOutputStream();
        byte[] b=new byte[1024];
        for (int n;(n=input.read(b))!=-1;) {
            if (result.size()+n>4096) throw new IOException("Oversized metadata");
            result.write(b,0,n);
        }
        return result.toByteArray();
    }

    private HttpURLConnection open(String address,long offset) throws IOException {
        URL url=new URL(address);
        for (int hops=0;hops<=5;hops++) {
            HttpURLConnection c=(HttpURLConnection)url.openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(20000);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept-Encoding","identity");
            if (offset>0) c.setRequestProperty("Range","bytes="+offset+"-");
            try {
                int code=c.getResponseCode();
                if (code==200 || (offset>0 && code==206)) return c;
                String next=c.getHeaderField("Location");
                if (code<300 || code>399 || next==null || address.startsWith(LOCAL)) throw new IOException("Download status "+code);
                url=new URL(url,next);
                if (!"https".equals(url.getProtocol()) || url.getUserInfo()!=null) throw new IOException("Unsafe redirect");
            } catch (IOException error) { c.disconnect(); throw error; }
            c.disconnect();
        }
        throw new IOException("Redirect limit");
    }

    String pin(String part) { return catalog.pins.get(part); }
    private Path partial(String part) { return cache.toPath().resolve(pin(part).substring(0,64)+".part"); }
    void extracted(String part) throws IOException {
        Files.deleteIfExists(partial(part));
        for (Path file : upstream) Files.deleteIfExists(file);
        upstream.clear();
    }

    InputStream upstream(String part,String address,String sha,long size) throws Exception {
        if (catalog.tag==null || size<1 || size>2000000000L ||
                !(address.startsWith("https://ca.us.mirror.archlinuxarm.org/aarch64/") ||
                  address.startsWith("https://github.com/BlackFireAlex/omarchy-android/releases/download/")))
            throw new IOException("Invalid upstream");
        Path path=cache.toPath().resolve(sha+".part");
        upstream.add(path);
        return fetch(part,address,path,sha,size);
    }

    InputStream download(String part) throws Exception {
        if (!requested) throw new IOException("Installed component missing; request repair");
        String sha=pin(part).substring(0,64);
        return fetch(part,layerOrigin()+sha+".gz",partial(part),sha,catalog.sizes.get(part));
    }

    Path editorArchive() throws Exception {
        Path path=cache.toPath().resolve(CodeEditor.SHA+".part");
        try (InputStream verified=fetch("editor",CodeEditor.URL,path,CodeEditor.SHA,CodeEditor.SIZE)) { return path; }
    }

    private InputStream fetch(String part,String address,Path path,String sha,long size) throws Exception {
        if (cancelled.getAsBoolean()) throw new InterruptedException();
        if (!Files.exists(path,LinkOption.NOFOLLOW_LINKS)) Files.createFile(path);
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) throw new IOException("Not a download file");
        long start=Files.size(path);
        if (start>size) { Files.delete(path); throw new IOException("Invalid partial download"); }
        long expanded=part.equals("editor") ? CodeEditor.EXPANDED : Long.parseLong(pin(part).split(" ")[2]);
        if (cache.getUsableSpace()<size-start+expanded+768L*1024*1024) throw new IOException("Insufficient disk space");
        if (start<size) {
            HttpURLConnection c=open(address,start);
            try {
                if (c.getResponseCode()==200) start=0;
                else if (!("bytes "+start+"-"+(size-1)+"/"+size).equals(c.getHeaderField("Content-Range"))) throw new IOException("Range mismatch");
                if (c.getContentLengthLong()!=-1 && c.getContentLengthLong()!=size-start) throw new IOException("Length mismatch");
                try (InputStream in=c.getInputStream(); OutputStream out=Files.newOutputStream(path,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS,
                        start==0 ? StandardOpenOption.TRUNCATE_EXISTING : StandardOpenOption.APPEND)) {
                    byte[] bytes=new byte[131072];
                    int shown=-1;
                    for (int n;(n=in.read(bytes))!=-1;) {
                        if (cancelled.getAsBoolean()) throw new InterruptedException();
                        start+=n;
                        if (start>size) throw new IOException("Excess data");
                        out.write(bytes,0,n);
                        int percent=(int)(100*start/size);
                        if (percent!=shown) { progress.update("download-"+part,percent); shown=percent; }
                    }
                    if (start!=size) throw new EOFException("Interrupted download");
                }
            } finally { c.disconnect(); }
        }
        progress.update("verify",0);
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        try (InputStream in=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=new byte[131072];
            for (int n;(n=in.read(bytes))!=-1;) {
                if (cancelled.getAsBoolean()) throw new InterruptedException();
                hash.update(bytes,0,n);
            }
        }
        if (!ImageStore.hex(hash.digest()).equals(sha)) {
            Files.delete(path);
            throw new SignatureException("Layer digest");
        }
        return Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS);
    }
}
