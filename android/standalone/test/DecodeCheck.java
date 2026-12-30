package org.omaroid.surface;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.ImageFormat;
import android.media.*;
import android.os.Bundle;
import android.os.SystemClock;

final class DecodeCheck {
    static void run(Context test,Bundle result) throws Exception {
        MediaExtractor source=new MediaExtractor();
        try (AssetFileDescriptor file=test.getAssets().openFd("pattern.mp4");
             ImageReader reader=ImageReader.newInstance(1920,1080,ImageFormat.PRIVATE,3)) {
            source.setDataSource(file.getFileDescriptor(),file.getStartOffset(),file.getLength());
            source.selectTrack(0);
            MediaFormat format=source.getTrackFormat(0);
            if (format.getInteger(MediaFormat.KEY_WIDTH)!=1920 || format.getInteger(MediaFormat.KEY_HEIGHT)!=1080
                    || !MediaFormat.MIMETYPE_VIDEO_AVC.equals(format.getString(MediaFormat.KEY_MIME))) throw new AssertionError(format);
            MediaCodec codec=MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            try {
                result.putString("decoder",codec.getName());
                if (!codec.getCodecInfo().isHardwareAccelerated()) throw new AssertionError("Software decoder");
                codec.configure(format,reader.getSurface(),null,0);
                codec.start();
                MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
                boolean eos=false;
                int frames=0;
                long deadline=SystemClock.elapsedRealtime()+20000;
                while (frames<48 && SystemClock.elapsedRealtime()<deadline) {
                    int input=eos ? -1 : codec.dequeueInputBuffer(5000);
                    if (input>=0) {
                        int size=source.readSampleData(codec.getInputBuffer(input),0);
                        eos=size<0;
                        codec.queueInputBuffer(input,0,Math.max(0,size),eos ? 0 : source.getSampleTime(),eos ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!eos) source.advance();
                    }
                    int output=codec.dequeueOutputBuffer(info,5000);
                    if (output>=0) {
                        codec.releaseOutputBuffer(output,info.size>0);
                        if (info.size>0) frames++;
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0) break;
                    }
                    try (Image image=reader.acquireLatestImage()) {
                        if (image!=null) result.putBoolean("surfaceFrame",true);
                    }
                }
                result.putInt("frames1080p",frames);
                if (frames<48 || !result.getBoolean("surfaceFrame")) throw new AssertionError("Missing video frames");
            } finally { codec.release(); }
        } finally { source.release(); }
    }
}
