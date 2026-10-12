package dev.loopy.desktop;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.FileDescriptor;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** A private PCM sink streams to Android routing; no microphone permission or network port. */
final class DesktopAudioPlayer implements AutoCloseable {
    private static final int RATE = 48000;
    private final Path fifo;
    private final AudioManager manager;
    private final AudioAttributes attributes;
    private final AudioFocusRequest focusRequest;
    private final String token;
    private final Thread worker;
    private volatile boolean closed, playing;
    private final PlaybackFocus focus = new PlaybackFocus();
    private volatile AudioTrack track;
    private long lastSound;
    private int recreations;
    private boolean focusRequested;
    volatile long framesWritten, playbackFrames, nonzeroBlocks;
    volatile int routeType, underruns;
    volatile String status = "starting";
    private final CountDownLatch initialized = new CountDownLatch(1);

    static DesktopAudioPlayer start(Context context, Path directory, String token) throws Exception {
        DesktopAudioPlayer player = new DesktopAudioPlayer(context, directory, token);
        Os.mkfifo(player.fifo.toString(), 0600);
        player.worker.start();
        boolean success = false;
        try {
            if (!player.initialized.await(2, TimeUnit.SECONDS)) throw new java.io.IOException("Android audio initialization timeout");
            if (!player.status.equals("ready")) throw new java.io.IOException("Android audio output unavailable");
            success = true; return player;
        } finally { if (!success) player.close(); }
    }

    private DesktopAudioPlayer(Context context, Path directory, String token) {
        this.token = token;
        fifo = directory.resolve("audio.pcm");
        manager = context.getSystemService(AudioManager.class);
        attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
        focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false).setOnAudioFocusChangeListener(change -> {
                if (change == AudioManager.AUDIOFOCUS_GAIN) focus.gained(false);
                else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) focus.gained(true);
                else focus.lost(change == AudioManager.AUDIOFOCUS_LOSS);
            }, new Handler(Looper.getMainLooper())).build();
        worker = new Thread(() -> pump(attributes), "linux-audio-output");
    }

    private void pump(AudioAttributes attributes) {
        FileDescriptor descriptor = null;
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            descriptor = Os.open(fifo.toString(), OsConstants.O_RDWR | OsConstants.O_NONBLOCK | OsConstants.O_CLOEXEC, 0);
            android.system.StructStat info = Os.fstat(descriptor);
            if ((info.st_mode & OsConstants.S_IFMT) != OsConstants.S_IFIFO || (info.st_mode & 0777) != 0600
                    || info.st_uid != android.os.Process.myUid()) throw new java.io.IOException("Owned PCM FIFO required");
            track = createTrack();
            status = "ready"; DesktopAudioControl.publish(fifo.getParent(), "ready"); initialized.countDown();
            StructPollfd poll = new StructPollfd(); poll.fd = descriptor; poll.events = (short)OsConstants.POLLIN;
            byte[] bytes = new byte[8192]; PcmFrames assembler = new PcmFrames();
            while (!closed) {
                if (DesktopAudioControl.consume(fifo.getParent(), token)) {
                    if (focusRequested) manager.abandonAudioFocusRequest(focusRequest);
                    focusRequested = false; focus.userResume();
                }
                Os.poll(new StructPollfd[]{poll}, 50);
                if ((poll.revents & OsConstants.POLLIN) != 0) {
                    int count = Os.read(descriptor, bytes, 0, bytes.length);
                    if (count > 0) assembler.accept(bytes, count, this::write);
                }
                if (playing && !focus.mayPlay()) pause(false);
                if (SystemClock.elapsedRealtime() - lastSound > 500 && !focus.waitingForGain()) pause(true);
                playbackFrames = Integer.toUnsignedLong(track.getPlaybackHeadPosition());
                underruns = track.getUnderrunCount();
                android.media.AudioDeviceInfo route = track.getRoutedDevice();
                routeType = route == null ? 0 : route.getType();
            }
        } catch (Exception failure) {
            status = "unavailable:" + failure.getClass().getSimpleName();
            DesktopAudioControl.publish(fifo.getParent(), "unavailable");
        }
        finally {
            initialized.countDown();
            if (descriptor != null) try { Os.close(descriptor); } catch (Exception ignored) { }
            AudioTrack current = track;
            try {
                if (current != null) {
                    try { if (current.getState() == AudioTrack.STATE_INITIALIZED) { current.pause(); current.flush(); } }
                    finally { current.release(); track = null; }
                }
            } finally { manager.abandonAudioFocusRequest(focusRequest); focus.idle(); playing = false; }
            if (closed) { status = "closed"; DesktopAudioControl.publish(fifo.getParent(), "closed"); }
        }
    }

    private void write(byte[] bytes, int count) throws Exception {
        boolean audible = PcmFrames.nonzero(bytes, count);
        if (audible) {
            nonzeroBlocks++; lastSound = SystemClock.elapsedRealtime();
            if (focus.mayRequest()) {
                focusRequested = true;
                focus.requested(manager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
            }
        }
        if (!focus.mayPlay() || (!playing && !audible)) return;
        track.setVolume(focus.volume());
        if (!playing) { track.play(); playing = true; }
        int position = 0;
        while (!closed && focus.mayPlay() && position < count) {
            int written = track.write(bytes, position, count - position, AudioTrack.WRITE_NON_BLOCKING);
            if (written == AudioTrack.ERROR_DEAD_OBJECT && recreations++ < 2) {
                track.release(); track = createTrack(); track.setVolume(focus.volume()); track.play();
                continue;
            }
            if (written < 0 || written % 4 != 0) throw new java.io.IOException("Android PCM write failed");
            if (written == 0) { Thread.sleep(2); continue; }
            position += written; framesWritten += written / 4;
        }
    }

    private AudioTrack createTrack() throws java.io.IOException {
        int minimum = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new java.io.IOException("Android PCM format unavailable");
        AudioTrack output = new AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(Math.max(minimum, 7680)).build();
        if (output.getState() != AudioTrack.STATE_INITIALIZED) { output.release(); throw new java.io.IOException("Android output not initialized"); }
        return output;
    }

    private void pause(boolean abandon) {
        if (playing) { track.pause(); track.flush(); playing = false; }
        if (abandon) {
            if (focusRequested) manager.abandonAudioFocusRequest(focusRequest);
            focusRequested = false; focus.idle();
        }
    }

    @Override public void close() {
        closed = true;
        if (Thread.currentThread() == worker || !worker.isAlive()) return;
        boolean interrupted = Thread.interrupted();
        try { worker.join(1500); }
        catch (InterruptedException cancellation) { interrupted = true; }
        finally { if (interrupted) Thread.currentThread().interrupt(); }
        if (worker.isAlive()) throw new IllegalStateException("Owned Android audio worker did not exit");
    }
}
