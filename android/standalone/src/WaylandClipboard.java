package org.omaroid.surface;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

final class WaylandClipboard implements AutoCloseable {
    private static final int LIMIT=65536;
    private final String lib;
    private final File root,rt,tmp,trace;
    private Process owner;
    private boolean closed;

    WaylandClipboard(String lib,File root,File rt,File tmp,File trace) {
        this.lib=lib;
        this.root=root;
        this.rt=rt;
        this.tmp=tmp;
        this.trace=trace;
    }

    private Process start(String... command) throws IOException {
        String[] sockets=rt.list((dir,name)->name.matches("wayland-[0-9]+"));
        if (closed || sockets==null || sockets.length!=1) throw new IOException("Wayland unavailable");
        List<String> args=new ArrayList<>(Arrays.asList(lib+"/libproot.so","-r",root.getPath(),"--kill-on-exit","-i","1000:1000","-w","/",
                "-b","/dev","-b","/proc","-b",tmp+":/tmp","-b",rt+":/run/user/1000","/usr/bin/env","-i","PATH=/usr/bin",
                "LANG=C.UTF-8","XDG_RUNTIME_DIR=/run/user/1000","WAYLAND_DISPLAY="+sockets[0]));
        Collections.addAll(args,command);
        ProcessBuilder builder=new ProcessBuilder(args).directory(tmp).redirectError(new File("/dev/null"));
        builder.environment().clear();
        builder.environment().put("PROOT_LOADER",lib+"/libloader.so");
        builder.environment().put("PROOT_TMP_DIR",trace.getPath());
        builder.environment().put("PROOT_EXITKILL","1");
        return builder.start();
    }

    private static byte[] text(String value) throws IOException {
        if (value==null || value.isEmpty() || value.length()>LIMIT || value.indexOf('\0')>=0) throw new IOException("Invalid text");
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length>LIMIT) throw new IOException("Text too long");
        return bytes;
    }

    synchronized String read() throws Exception {
        Process paste=start("/usr/bin/wl-paste","--no-newline","--type","text");
        FutureTask<String> result=new FutureTask<>(()->{
            try (InputStream in=paste.getInputStream(); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] bytes=new byte[8192];
                for (int n;(n=in.read(bytes))!=-1;) {
                    if (out.size()+n>LIMIT) throw new IOException("Text too long");
                    out.write(bytes,0,n);
                }
                if (paste.waitFor()!=0) throw new IOException("No clipboard text");
                String value=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
                text(value);
                return value;
            }
        });
        new Thread(result,"WaylandRead").start();
        try { return result.get(4,TimeUnit.SECONDS); }
        finally { paste.destroyForcibly(); }
    }

    synchronized void write(String value) throws Exception {
        byte[] bytes=text(value);
        Process copy=start("/usr/bin/wl-copy","--foreground","--type","text/plain;charset=utf-8");
        FutureTask<Void> send=new FutureTask<>(()->{
            try (OutputStream out=copy.getOutputStream()) { out.write(bytes); }
            return null;
        });
        new Thread(send,"WaylandWrite").start();
        try {
            send.get(4,TimeUnit.SECONDS);
            if (copy.waitFor(150,TimeUnit.MILLISECONDS) || !value.equals(read())) throw new IOException("Clipboard rejected");
            if (owner!=null) owner.destroyForcibly();
            owner=copy;
        } finally {
            if (owner!=copy) copy.destroyForcibly();
        }
    }

    @Override public synchronized void close() {
        closed=true;
        if (owner!=null) owner.destroyForcibly();
    }
}
