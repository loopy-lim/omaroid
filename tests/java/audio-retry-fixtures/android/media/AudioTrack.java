package android.media;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** Controlled output failure and blocking recovery; no fake session supervisor. */
public class AudioTrack {
    public static final int STATE_INITIALIZED = 1, MODE_STREAM = 1,
        PERFORMANCE_MODE_LOW_LATENCY = 1, WRITE_NON_BLOCKING = 1, ERROR_DEAD_OBJECT = -6;
    public static final AtomicInteger attempts = new AtomicInteger(), active = new AtomicInteger(), maximum = new AtomicInteger();
    public static boolean failFirst, blockSecond;
    public static Path scope;
    private boolean released;
    public static int getMinBufferSize(int rate, int channels, int format) {
        int attempt = attempts.incrementAndGet();
        if (failFirst && attempt == 1) return -1;
        if (blockSecond && attempt == 2) {
            try {
                Files.writeString(scope.resolve("native-second-pending"), "ready\n");
                long deadline = System.nanoTime() + 5000000000L;
                while (!Files.exists(scope.resolve("native-second-release")) && System.nanoTime() < deadline)
                    Thread.sleep(10);
                if (!Files.exists(scope.resolve("native-second-release"))) return -1;
            } catch (Exception failure) { return -1; }
        }
        return 1024;
    }
    public static class Builder {
        public Builder setAudioAttributes(AudioAttributes ignored) { return this; }
        public Builder setAudioFormat(AudioFormat ignored) { return this; }
        public Builder setTransferMode(int ignored) { return this; }
        public Builder setPerformanceMode(int ignored) { return this; }
        public Builder setBufferSizeInBytes(int ignored) { return this; }
        public AudioTrack build() {
            maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
            return new AudioTrack();
        }
    }
    public int getState() { return STATE_INITIALIZED; }
    public int getPlaybackHeadPosition() { return 0; }
    public int getUnderrunCount() { return 0; }
    public AudioDeviceInfo getRoutedDevice() { return null; }
    public void setVolume(float ignored) { }
    public void play() { }
    public void pause() { }
    public void flush() { }
    public int write(byte[] bytes, int offset, int count, int mode) { return count; }
    public synchronized void release() { if (!released) { released = true; active.decrementAndGet(); } }
}
