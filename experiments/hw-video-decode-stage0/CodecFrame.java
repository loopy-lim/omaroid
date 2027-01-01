import android.graphics.ImageFormat;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.os.SystemClock;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

public final class CodecFrame {
    private static int sample(Image.Plane plane, int x, int y) {
        ByteBuffer bytes = plane.getBuffer();
        return bytes.get(bytes.position() + plane.getRowStride() * y + plane.getPixelStride() * x) & 255;
    }

    private static void verify(Image frame) {
        if (frame == null || frame.getFormat() != ImageFormat.YUV_420_888 ||
                frame.getWidth() != 176 || frame.getHeight() != 144) throw new AssertionError("format");
        Image.Plane[] planes = frame.getPlanes();
        int[] yuv = new int[3];
        for (int y : new int[]{16, 72, 126}) {
            for (int x : new int[]{16, 88, 158}) {
                yuv[0] = sample(planes[0], x, y);
                yuv[1] = sample(planes[1], x / 2, y / 2);
                yuv[2] = sample(planes[2], x / 2, y / 2);
                if (Math.abs(yuv[0] - 81) > 8 || Math.abs(yuv[1] - 90) > 8 || Math.abs(yuv[2] - 240) > 8)
                    throw new AssertionError(Arrays.toString(yuv));
            }
        }
        System.out.println("red samples=9 YUV=" + Arrays.toString(yuv));
    }

    private static void verifySurface(ImageReader reader) {
        long deadline = SystemClock.elapsedRealtime() + 2000;
        while (SystemClock.elapsedRealtime() < deadline) {
            try (Image image = reader.acquireNextImage()) {
                if (image == null) {
                    SystemClock.sleep(10);
                    continue;
                }
                try (HardwareBuffer buffer = image.getHardwareBuffer()) {
                    if (buffer == null || buffer.getWidth() < 176 || buffer.getHeight() < 144 ||
                            (buffer.getUsage() & HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE) == 0)
                        throw new AssertionError("hardware buffer");
                    System.out.println("AHB " + buffer.getWidth() + "x" + buffer.getHeight() + " format=" + buffer.getFormat());
                }
                return;
            }
        }
        throw new AssertionError("image timeout");
    }

    public static void main(String[] args) throws Exception {
        byte[] stream = Files.readAllBytes(Paths.get(args[0]));
        if (stream.length != 720) throw new AssertionError("fixture");
        decode(stream, null);
        try (ImageReader reader = ImageReader.newInstance(176, 144, ImageFormat.PRIVATE, 2,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)) {
            decode(stream, reader);
        }
    }

    static MediaCodec hardwareDecoder() throws java.io.IOException {
        MediaCodec codec = MediaCodec.createByCodecName("c2.qti.avc.decoder");
        if (codec.getCodecInfo().isHardwareAccelerated()) return codec;
        codec.release();
        throw new AssertionError("software codec");
    }

    private static void decode(byte[] stream, ImageReader reader) throws Exception {
        MediaCodec codec = hardwareDecoder();
        try {
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 176, 144);
            if (reader == null)
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            codec.configure(format, reader == null ? null : reader.getSurface(), null, 0);
            codec.start();
            int input = codec.dequeueInputBuffer(2000000);
            if (input < 0) throw new AssertionError("input timeout");
            codec.getInputBuffer(input).put(stream);
            codec.queueInputBuffer(input, 0, stream.length, 123456, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (SystemClock.elapsedRealtime() < deadline) {
                int output = codec.dequeueOutputBuffer(info, 100000);
                if (output < 0) continue;
                try {
                    if (info.size <= 0 || info.presentationTimeUs != 123456) throw new AssertionError("empty frame");
                    if (reader == null) {
                        try (Image frame = codec.getOutputImage(output)) { verify(frame); }
                    }
                } finally {
                    codec.releaseOutputBuffer(output, reader != null);
                }
                if (reader != null) verifySurface(reader);
                codec.stop();
                System.out.println("decoded " + codec.getName());
                return;
            }
            throw new AssertionError("output timeout");
        } finally {
            codec.release();
        }
    }
}
