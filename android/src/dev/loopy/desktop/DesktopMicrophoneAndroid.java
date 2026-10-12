package dev.loopy.desktop;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** Android capture is instantiated only after current explicit consent and source readiness. */
final class DesktopMicrophoneAndroid implements DesktopMicrophone.Factory {
    private final Context context;
    private final DesktopMicrophoneFiles files;
    private volatile int routeType;
    private volatile long frames;

    DesktopMicrophoneAndroid(Context context, Path directory, String token) throws Exception {
        this.context = context.getApplicationContext();
        files = new DesktopMicrophoneFiles(directory, token);
        StructStat info = Os.lstat(files.directory.toString());
        if (info.st_uid != android.os.Process.myUid()) throw new IOException("App-owned microphone directory required");
    }
    int routeType() { return routeType; }
    long frames() { return frames; }
    @Override public boolean allowed() { return permission(); }
    @Override public DesktopMicrophone.Endpoint endpoint(String activation) throws Exception { return new Pipe(activation); }
    @Override public DesktopMicrophone.Capture capture() throws Exception {
        if (!permission()) throw new IOException("Microphone permission unavailable");
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
        return new Recorder();
    }
    private boolean permission() {
        return context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }
    private final class Pipe implements DesktopMicrophone.Endpoint {
        private final String activation;
        private final Path fifo;
        private FileDescriptor descriptor;
        private FileDescriptor drain;
        private StructStat identity;
        private boolean requested, closed, clean;

        Pipe(String activation) throws Exception {
            this.activation = activation;
            fifo = files.activation(activation);
            try {
                Os.mkfifo(fifo.toString(), 0600);
                files.publish("start", activation); requested = true;
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
                while (!sourceState("armed") && !sourceState("running")) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Microphone enable cancelled");
                    if (System.nanoTime() >= deadline || sourceState("unavailable")) throw new IOException("Microphone source unavailable");
                    Thread.sleep(20);
                }
                files.current();
                descriptor = Os.open(fifo.toString(), OsConstants.O_WRONLY | OsConstants.O_NONBLOCK
                    | OsConstants.O_CLOEXEC | OsConstants.O_NOFOLLOW, 0);
                identity = Os.fstat(descriptor);
                if ((identity.st_mode & OsConstants.S_IFMT) != OsConstants.S_IFIFO
                        || (identity.st_mode & 0777) != 0600 || identity.st_uid != android.os.Process.myUid())
                    throw new IOException("Owned microphone FIFO required");
                drain = Os.open(fifo.toString(), OsConstants.O_RDONLY | OsConstants.O_NONBLOCK
                    | OsConstants.O_CLOEXEC | OsConstants.O_NOFOLLOW, 0);
                StructStat reader = Os.fstat(drain);
                if (reader.st_ino != identity.st_ino || reader.st_dev != identity.st_dev) throw new IOException("Microphone FIFO changed");
            } catch (Exception failure) { close(); throw failure; }
        }
        private boolean sourceState(String state) {
            try {
                JSONObject value = new JSONObject(files.state());
                long age = files.stateAgeMillis();
                return value.length() == 4 && age >= 0 && age <= 1000 && files.token.equals(value.getString("session"))
                    && activation.equals(value.getString("activation")) && state.equals(value.getString("state"));
            } catch (Exception unavailable) { return false; }
        }
        @Override public long captureEpoch() {
            try {
                JSONObject value = new JSONObject(files.state());
                long age = files.stateAgeMillis();
                if (value.length() != 4 || age < 0 || age > 1000 || !files.token.equals(value.getString("session"))
                        || !activation.equals(value.getString("activation"))) return -1;
                if ("armed".equals(value.getString("state"))) return 0;
                long epoch = value.getLong("epoch");
                return "running".equals(value.getString("state")) && epoch > 0 ? epoch : -1;
            } catch (Exception unavailable) { return -1; }
        }
        @Override public void discard() throws Exception {
            byte[] stale = new byte[1920]; int total = 0;
            try {
                while (true) {
                    int count;
                    try { count = Os.read(drain, stale, 0, stale.length); }
                    catch (ErrnoException empty) { if (empty.errno == OsConstants.EAGAIN) break; throw empty; }
                    if (count == 0) break;
                    total += count;
                    java.util.Arrays.fill(stale, (byte)0);
                    if (total > 65536) throw new IOException("Microphone stale FIFO budget exceeded");
                }
            } finally { java.util.Arrays.fill(stale, (byte)0); }
        }
        @Override public int write(byte[] bytes, int count) throws Exception {
            if (closed || descriptor == null) throw new IOException("Closed microphone transport");
            files.current();
            try {
                int written = Os.write(descriptor, bytes, 0, count);
                frames += written / 2;
                return written;
            } catch (ErrnoException full) {
                if (full.errno == OsConstants.EAGAIN) return 0;
                throw full;
            }
        }
        @Override public void close() {
            if (closed) return;
            closed = true;
            boolean interrupted = Thread.interrupted();
            if (descriptor != null) try { Os.close(descriptor); } catch (Exception ignored) { }
            if (drain != null) try { Os.close(drain); } catch (Exception ignored) { }
            descriptor = null;
            drain = null;
            boolean stopped = !requested;
            try {
                if (requested) {
                    files.publish("stop", activation);
                    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(800);
                    while (!(stopped = sourceState("off")) && System.nanoTime() < deadline) Thread.sleep(20);
                }
                if (stopped) {
                    clean = true;
                    StructStat actual = Os.lstat(fifo.toString());
                    if ((actual.st_mode & OsConstants.S_IFMT) == OsConstants.S_IFIFO && actual.st_uid == android.os.Process.myUid()
                            && (actual.st_mode & 0777) == 0600 && (identity == null
                            || (actual.st_ino == identity.st_ino && actual.st_dev == identity.st_dev))) {
                        Files.delete(fifo); Files.delete(fifo.getParent());
                    }
                }
            } catch (Exception unavailable) { /* Unacknowledged source retains its own transient FIFO until session cleanup. */ }
            finally { if (interrupted) Thread.currentThread().interrupt(); }
        }
        @Override public boolean clean() { return clean; }
    }
    private final class Recorder implements DesktopMicrophone.Capture {
        private final AudioRecord record;
        private final AtomicBoolean released = new AtomicBoolean();
        private volatile boolean silenced;
        private final AudioManager.AudioRecordingCallback changes = new AudioManager.AudioRecordingCallback() {
            @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> ignored) {
                if (Build.VERSION.SDK_INT >= 29 && !released.get()) {
                    AudioRecordingConfiguration current = record.getActiveRecordingConfiguration();
                    silenced = current != null && current.isClientSilenced();
                }
            }
        };

        Recorder() throws Exception {
            int minimum = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IOException("Microphone PCM format unavailable");
            record = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(minimum, 3840)).build();
            try {
                if (record.getState() != AudioRecord.STATE_INITIALIZED || !permission()) throw new IOException("Microphone initialization unavailable");
                if (Build.VERSION.SDK_INT >= 29) record.registerAudioRecordingCallback(context.getMainExecutor(), changes);
            } catch (Exception failure) { close(); throw failure; }
        }
        @Override public boolean allowed() {
            AudioManager manager = context.getSystemService(AudioManager.class);
            return !released.get() && permission() && !silenced && manager != null && !manager.isMicrophoneMute();
        }
        @Override public void start() throws Exception {
            if (!allowed()) throw new IOException("Microphone capture unavailable");
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("Microphone did not start");
        }
        @Override public int read(byte[] bytes) {
            int count = record.read(bytes, 0, bytes.length, AudioRecord.READ_NON_BLOCKING);
            AudioDeviceInfo route = record.getRoutedDevice(); routeType = route == null ? 0 : route.getType();
            return count;
        }
        @Override public void close() {
            if (!released.compareAndSet(false, true)) return;
            try {
                if (Build.VERSION.SDK_INT >= 29) record.unregisterAudioRecordingCallback(changes);
                if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) record.stop();
            } catch (RuntimeException unavailable) { /* release still owns this recorder. */ }
            finally { record.release(); }
        }
    }
}
