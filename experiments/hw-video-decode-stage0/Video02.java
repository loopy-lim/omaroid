import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import android.hardware.SyncFence;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;
import java.io.FileInputStream;
import java.time.Duration;

public final class Video02 {
    private static final int WIDTH = 320, HEIGHT = 192, FRAMES = 50, STEP_US = 40000;
    private static final int[] PLACE = {1, 3, 9, 27};
    private static java.io.OutputStream stream;
    private static native String begin(boolean full);
    private static native byte[] sample(HardwareBuffer buffer);
    private static native void end();

    private static void checkPixels(byte[] rgba, int n) {
        StringBuilder row = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            int channel = (n / PLACE[i % 4] + i % 4) % 3;
            int offset = stream == null ? 4 * i : 4 * ((32 + 64 * (i / 4)) * WIDTH + 40 + 80 * (i % 4));
            int r = rgba[offset] & 255, g = rgba[offset + 1] & 255, b = rgba[offset + 2] & 255;
            if (i < 4) row.append(" ").append(r).append('/').append(g).append('/').append(b);
            for (int c = 0; c < 3; c++) {
                int actual = rgba[offset + c] & 255;
                if (Math.abs(actual - (channel == c ? 255 : 0)) > 48)
                    throw new AssertionError("frame=" + n + " pixel=" + i + " expected=" + "RGB".charAt(channel)
                            + " actual=" + r + "/" + g + "/" + b);
            }
        }
        System.out.println("frame=" + n + " ptsUs=" + n * STEP_US + " RGB=" + row);
    }

    private static void checkImage(ImageReader reader, int n) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 2000;
        while (SystemClock.elapsedRealtime() < deadline) {
            try (Image image = reader.acquireNextImage()) {
                if (image == null) {
                    SystemClock.sleep(2);
                    continue;
                }
                if (image.getFormat() != ImageFormat.PRIVATE || image.getTimestamp() != n * STEP_US * 1000L)
                    throw new AssertionError("frame=" + n + " format=" + image.getFormat() + " timestampNs=" + image.getTimestamp());
                try (SyncFence fence = image.getFence()) {
                    if (fence.isValid() && !fence.await(Duration.ofSeconds(2))) throw new AssertionError("acquire fence");
                }
                try (HardwareBuffer buffer = image.getHardwareBuffer()) {
                    if (buffer == null || buffer.getWidth() != WIDTH || buffer.getHeight() != HEIGHT ||
                            (buffer.getUsage() & HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE) == 0)
                        throw new AssertionError("unexpected AHB " + buffer);
                    if (n == 0) System.out.println("PRIVATE AHB " + WIDTH + "x" + HEIGHT + " format="
                            + buffer.getFormat() + " usage=" + Long.toHexString(buffer.getUsage()));
                    byte[] pixels = sample(buffer);
                    checkPixels(pixels, n);
                    if (stream != null) stream.write(pixels);
                }
                return;
            }
        }
        throw new AssertionError("image timeout frame=" + n);
    }

    private static void decode(MediaExtractor clip, ImageReader reader) throws Exception {
        MediaFormat format = clip.getTrackFormat(0);
        if (!MediaFormat.MIMETYPE_VIDEO_AVC.equals(format.getString(MediaFormat.KEY_MIME)) ||
                format.getInteger(MediaFormat.KEY_WIDTH) != WIDTH || format.getInteger(MediaFormat.KEY_HEIGHT) != HEIGHT)
            throw new AssertionError("unexpected clip " + format);
        clip.selectTrack(0);
        MediaCodec codec = CodecFrame.hardwareDecoder();
        try {
            System.out.println("hardware=true decoder=" + codec.getName());
            codec.configure(format, reader.getSurface(), null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean eos = false;
            int submitted = 0, checked = 0;
            long deadline = SystemClock.elapsedRealtime() + 30000;
            while (SystemClock.elapsedRealtime() < deadline) {
                int in = eos ? -1 : codec.dequeueInputBuffer(5000);
                if (in >= 0) {
                    int size = clip.readSampleData(codec.getInputBuffer(in), 0);
                    if (size < 0) {
                        codec.queueInputBuffer(in, 0, 0, submitted * STEP_US, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        eos = true;
                    } else {
                        if (submitted >= FRAMES || clip.getSampleTime() != submitted * STEP_US)
                            throw new AssertionError("input PTS frame=" + submitted);
                        codec.queueInputBuffer(in, 0, size, clip.getSampleTime(), 0);
                        submitted++;
                        clip.advance();
                    }
                }
                int out = codec.dequeueOutputBuffer(info, 5000);
                if (out < 0) continue;
                if (info.size > 0) {
                    if (info.presentationTimeUs != checked * STEP_US) throw new AssertionError("output PTS frame=" + checked);
                    codec.releaseOutputBuffer(out, info.presentationTimeUs * 1000L);
                    checkImage(reader, checked++);
                } else {
                    codec.releaseOutputBuffer(out, false);
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    if (!eos || submitted != FRAMES || checked != FRAMES)
                        throw new AssertionError("early EOS submitted=" + submitted + " checked=" + checked);
                    codec.stop();
                    return;
                }
            }
            throw new AssertionError("decode timeout submitted=" + submitted + " checked=" + checked);
        } finally {
            codec.release();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 3 && args[2].equals("--rgba")) {
            stream = new java.io.FileOutputStream(java.io.FileDescriptor.out);
            System.setOut(System.err);
        }
        System.load(args[0]);
        System.out.println("GL_RENDERER=" + begin(stream != null));
        MediaExtractor clip = new MediaExtractor();
        try (FileInputStream input = new FileInputStream(args[1]);
             ImageReader reader = ImageReader.newInstance(WIDTH, HEIGHT, ImageFormat.PRIVATE, 2,
                     HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)) {
            clip.setDataSource(input.getFD());
            decode(clip, reader);
        } finally {
            clip.release();
            end();
        }
        System.out.println("VIDEO02 PASS frames=" + FRAMES + " samples=" + FRAMES * 12 + " EOS=true");
    }
}
