import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;

public final class Player08 {
    private static MediaCodec decoder(MediaFormat format) throws Exception {
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder() || !info.isHardwareAccelerated() || info.isAlias()) continue;
            for (String type : info.getSupportedTypes()) {
                if (type.equals(MediaFormat.MIMETYPE_VIDEO_AVC) && info.getCapabilitiesForType(type).isFormatSupported(format))
                    return MediaCodec.createByCodecName(info.getName());
            }
        }
        throw new IllegalStateException("no hardware AVC decoder for this format");
    }

    private static void pack(Image image, int width, int height, byte[] frame, byte[] row) {
        if (image == null || image.getFormat() != ImageFormat.YUV_420_888)
            throw new IllegalStateException("expected flexible 8-bit YUV420");
        Rect crop = image.getCropRect();
        if (crop.width() != width || crop.height() != height || ((crop.left | crop.top) & 1) != 0)
            throw new IllegalStateException("unsupported crop " + crop);
        int offset = 0;
        Image.Plane[] planes = image.getPlanes();
        for (int i = 0; i < 3; i++) {
            int shift = i == 0 ? 0 : 1;
            int w = width >> shift, h = height >> shift;
            int step = planes[i].getPixelStride(), stride = planes[i].getRowStride();
            if (step != 1 && step != 2) throw new IllegalStateException("unexpected pixel stride");
            ByteBuffer data = planes[i].getBuffer();
            int base = data.position() + (crop.top >> shift) * stride + (crop.left >> shift) * step;
            for (int y = 0; y < h; y++) {
                data.position(base + y * stride);
                if (step == 1) {
                    data.get(frame, offset, w);
                } else {
                    data.get(row, 0, w * 2 - 1);
                    for (int x = 0; x < w; x++) frame[offset + x] = row[2 * x];
                }
                offset += w;
            }
        }
    }

    private static void decode(MediaExtractor clip, MediaFormat format, long start, DataOutputStream output) throws Exception {
        int width = format.getInteger(MediaFormat.KEY_WIDTH), height = format.getInteger(MediaFormat.KEY_HEIGHT);
        long duration = format.getLong(MediaFormat.KEY_DURATION);
        if (width <= 0 || height <= 0 || (width | height) % 2 != 0 || (long) width * height > 1920 * 1080 ||
                format.getInteger(MediaFormat.KEY_ROTATION, 0) != 0 || start < 0 || start >= duration)
            throw new IllegalArgumentException("unsupported geometry, rotation or seek");
        if (start > 0) clip.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        MediaCodec codec = decoder(format);
        try {
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec.configure(format, null, null, 0);
            codec.start();
            output.writeBytes(codec.getName() + " " + width + " " + height + " " + duration + "\n");
            byte[] frame = new byte[width * height * 3 / 2], row = new byte[width * 2];
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean eof = false;
            int decoded = 0, sent = 0;
            long lastProgress = SystemClock.elapsedRealtime();
            while (true) {
                if (SystemClock.elapsedRealtime() - lastProgress > 10000) throw new IllegalStateException("codec stalled");
                int in = eof ? -1 : codec.dequeueInputBuffer(2000);
                if (in >= 0) {
                    int size = clip.readSampleData(codec.getInputBuffer(in), 0);
                    eof = size < 0;
                    if (!eof && (clip.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0)
                        throw new IllegalArgumentException("encrypted input");
                    codec.queueInputBuffer(in, 0, eof ? 0 : size, eof ? 0 : clip.getSampleTime(),
                            eof ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    if (!eof) clip.advance();
                }
                int out = codec.dequeueOutputBuffer(info, 5000);
                if (out < 0) continue;
                boolean send = info.size > 0 && info.presentationTimeUs >= start;
                try {
                    if (info.size > 0) decoded++;
                    if (send) {
                        try (Image image = codec.getOutputImage(out)) {
                            pack(image, width, height, frame, row);
                        }
                    }
                } finally {
                    codec.releaseOutputBuffer(out, false);
                }
                if (send) {
                    output.writeLong(info.presentationTimeUs);
                    output.write(frame);
                    sent++;
                }
                lastProgress = SystemClock.elapsedRealtime();
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
            codec.stop();
            System.err.println("MEDIA08 hardware=true decoder=" + codec.getName() + " decoded=" + decoded + " sent=" + sent);
            if (sent == 0) throw new IllegalStateException("no frames at requested timestamp");
            output.writeLong(-decoded);
        } finally {
            codec.release();
        }
    }

    public static void main(String[] args) throws Exception {
        play(args);
        System.exit(0);
    }

    private static void play(String[] args) throws Exception {
        MediaExtractor clip = new MediaExtractor();
        try (FileInputStream file = new FileInputStream(args[0]);
             DataOutputStream output = new DataOutputStream(new FileOutputStream(FileDescriptor.out))) {
            clip.setDataSource(file.getFD());
            for (int i = 0; i < clip.getTrackCount(); i++) {
                MediaFormat format = clip.getTrackFormat(i);
                if (MediaFormat.MIMETYPE_VIDEO_AVC.equals(format.getString(MediaFormat.KEY_MIME))) {
                    clip.selectTrack(i);
                    decode(clip, format, Long.parseLong(args[1]), output);
                    return;
                }
            }
            throw new IllegalArgumentException("no AVC video track");
        } finally {
            clip.release();
        }
    }
}
