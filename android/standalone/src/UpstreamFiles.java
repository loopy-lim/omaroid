package org.omaroid.surface;

import java.io.*;
import java.nio.file.*;
import java.util.function.BooleanSupplier;
import org.tukaani.xz.SingleXZInputStream;

final class UpstreamFiles implements Closeable {
    private final RemoteImages remote;
    private final BooleanSupplier cancelled;
    private final String part;
    private final byte[] buffer;
    private final ImageStore.Progress progress;
    private InputStream source;
    private long position, previousOffset;
    private Path previous;

    UpstreamFiles(RemoteImages remote, BooleanSupplier cancelled, String part, byte[] buffer, ImageStore.Progress progress) {
        this.remote=remote;
        this.cancelled=cancelled;
        this.part=part;
        this.buffer=buffer;
        this.progress=progress;
    }

    private void transfer(InputStream in,OutputStream out,long left) throws IOException,InterruptedException {
        while (left>0) {
            if (cancelled.getAsBoolean()) throw new InterruptedException();
            int n=in.read(buffer,0,(int)Math.min(left,buffer.length));
            if (n<=0) throw new EOFException("Short upstream archive");
            if (out!=null) out.write(buffer,0,n);
            left-=n;
        }
    }

    void copy(DataInputStream recipe,Path file,int size,OutputStream out) throws Exception {
        if (remote==null) throw new IOException("Unexpected upstream entry");
        long offset=recipe.readLong();
        if (offset<0) {
            close();
            offset=~offset;
            String url=recipe.readUTF();
            byte[] sha=new byte[32];
            recipe.readFully(sha);
            long length=recipe.readLong(), start=recipe.readLong();
            if (start<0 || start>=length) throw new IOException("Invalid archive offset");
            source=new BufferedInputStream(remote.upstream(part,url,ImageStore.hex(sha),length),131072);
            transfer(source,null,start);
            source=new SingleXZInputStream(source,65536);
            previous=null;
            position=0;
            progress.update(part.equals("surface") ? "desktop" : part,0);
        }
        if (source==null || offset>1L<<34) throw new IOException("Invalid reference");
        if (previous!=null && previousOffset==offset && position==offset+size) {
            try (InputStream in=Files.newInputStream(previous,LinkOption.NOFOLLOW_LINKS)) { transfer(in,out,size); }
        } else {
            if (offset<position) throw new IOException("Overlapping archive records");
            transfer(source,null,offset-position);
            transfer(source,out,size);
            position=offset+size;
        }
        previousOffset=offset;
        previous=file;
    }

    @Override public void close() throws IOException {
        if (source!=null) source.close();
    }
}
