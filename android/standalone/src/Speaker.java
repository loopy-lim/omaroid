package org.omaroid.surface;

import android.media.*;
import android.system.*;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import static android.system.OsConstants.*;

final class Speaker extends Thread implements AutoCloseable {
    private final String path;
    private final boolean mutedTest;
    private volatile boolean stopping;
    private int bursts;
    private Exception error;

    Speaker(File runtime, boolean mutedTest) {
        super("DesktopAudio");
        path=new File(runtime,"audio.fifo").getPath();
        this.mutedTest=mutedTest;
    }

    @Override public void run() {
        FileDescriptor fd=null;
        AudioTrack track=null;
        try {
            for (int i=0; i<200 && !stopping; i++) {
                try { fd=Os.open(path,O_RDWR|O_CLOEXEC|O_NONBLOCK|O_NOFOLLOW,0); break; }
                catch (ErrnoException e) { if (e.errno!=ENOENT) throw e; }
                Thread.sleep(50);
            }
            if (stopping) return;
            if (fd==null || !S_ISFIFO(Os.fstat(fd).st_mode)) throw new IOException("Missing PCM pipe");
            StructPollfd poll=new StructPollfd();
            poll.fd=fd;
            poll.events=(short)POLLIN;
            StructPollfd[] watch={poll};
            byte[] bytes=new byte[4096];
            int dataBytes=0;
            while (!stopping) {
                if (Os.poll(watch,250)==0) {
                    if (track!=null) {
                        if (mutedTest && dataBytes>0) {
                            int played=track.getPlaybackHeadPosition();
                            if (dataBytes<4096 || played<8192) throw new IOException("Incomplete audio burst");
                            android.util.Log.i("OmaroidCheck","PCM burst="+(++bursts)+" nonzero="+dataBytes+" playbackHead="+played);
                            dataBytes=0;
                        }
                        track.release();
                        track=null;
                    }
                    continue;
                }
                int count=Os.read(fd,bytes,0,bytes.length);
                if (count<=0 || count%4!=0) throw new IOException("Incomplete PCM");
                if (track==null) {
                    AudioFormat format=new AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
                    int min=AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT);
                    track=new AudioTrack.Builder().setAudioFormat(format).setBufferSizeInBytes(Math.max(16384,min)).build();
                    if (mutedTest && track.setVolume(0)!=AudioTrack.SUCCESS) throw new IOException("Cannot mute test");
                    track.play();
                }
                if (mutedTest) for (int i=0;i<count;i++) if (bytes[i]!=0) dataBytes++;
                for (int at=0; at<count && !stopping;) {
                    int n=track.write(bytes,at,count-at,AudioTrack.WRITE_NON_BLOCKING);
                    if (n<0) throw new IOException("PCM write failed: "+n);
                    if (n==0) Thread.sleep(8);
                    at+=n;
                }
            }
        } catch (Exception failure) {
            error=failure;
            android.util.Log.w("Omaroid","Audio output unavailable",failure);
        } finally {
            if (track!=null) track.release();
            if (fd!=null) try { Os.close(fd); } catch (ErrnoException ignored) {}
        }
    }

    @Override public void close() throws InterruptedException {
        stopping=true;
        join(2000);
        if (isAlive()) throw new IllegalStateException("Audio still active");
        if (mutedTest) {
            if (error!=null || bursts!=2) throw new IllegalStateException("Expected two audio bursts, got "+bursts,error);
        }
    }
}
