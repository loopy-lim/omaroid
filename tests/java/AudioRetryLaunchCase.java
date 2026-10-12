package dev.loopy.desktop;

import android.content.Context;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Emits fixed public metadata; no fake retry implementation or request consumer. */
public final class AudioRetryLaunchCase {
    private static final String TOKEN = "owned-audio-retry-current";
    static void waitFor(Path path, long milliseconds) throws Exception {
        long deadline = System.nanoTime() + milliseconds * 1000000;
        while (!Files.exists(path) && System.nanoTime() < deadline) Thread.sleep(10);
        if (!Files.exists(path)) throw new AssertionError("Owned fixture signal timeout");
    }
    static Object fifoKey(Path audio) throws Exception {
        return Files.readAttributes(audio.resolve("audio.pcm"), BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS).fileKey();
    }
    static void write(Path path, String text) throws Exception { Files.writeString(path, text); }
    public static void main(String[] arguments) throws Exception {
        Path scope = Path.of(arguments[1]); String scenario = arguments[0];
        Path runtime = Files.createDirectory(scope.resolve("o12345678"));
        Files.setPosixFilePermissions(runtime, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        Path audio = DesktopAudioFiles.prepare(runtime, "/run/loopy/o12345678", TOKEN);
        Context context = new Context(scope.toFile()); AudioTrack.scope = scope;
        AudioTrack.failFirst = scenario.equals("failed-first") || scenario.equals("duplicate-recovery");
        AudioTrack.blockSecond = scenario.equals("duplicate-recovery");
        DesktopSessionService.activeToken = TOKEN;
        if (scenario.equals("player-only")) { standalone(context, scope, audio); return; }
        RuntimeSession session = new RuntimeSession(scope);
        var constructor = OmarchyDesktopLaunch.class.getDeclaredConstructor(Context.class, RuntimeSession.class,
            Path.class, String.class, List.class, boolean.class, Path.class);
        constructor.setAccessible(true);
        OmarchyDesktopLaunch launch = constructor.newInstance(context, session, runtime, TOKEN,
            List.of("/usr/bin/env", "LOOPY_SESSION=" + TOKEN), false, audio);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<RuntimeResult> result = new AtomicReference<>();
        Thread owner = new Thread(() -> {
            try { result.set(launch.runPersistent()); } catch (Throwable failed) { failure.set(failed); }
        }, "actual-omarchy-launcher");
        try {
            owner.start(); waitFor(scope.resolve("desktop.ready"), 3000);
            long pid = Long.parseLong(Files.readString(scope.resolve("desktop.pid")).trim());
            ProcessHandle original = ProcessHandle.of(pid).orElseThrow();
            Object born = original.info().startInstant().orElseThrow();
            Object fifo = fifoKey(audio);
            Thread.sleep(150);
            write(scope.resolve("fixture.ready"), "{\"pid\":" + pid + ",\"attempts\":"
                + AudioTrack.attempts.get() + ",\"audio\":\"o12345678/audio\"}\n");
            waitFor(scope.resolve("driver-requested"), 3000);
            if (scenario.equals("stale-owner")) {
                DesktopSessionService.activeToken = "different-current-session";
                write(scope.resolve("owner-changed"), "ready\n");
                waitFor(scope.resolve("driver-published"), 3000);
            }
            long deadline = System.nanoTime() + 2200000000L;
            while (System.nanoTime() < deadline) {
                if (scenario.equals("duplicate-recovery") && Files.exists(scope.resolve("native-second-pending")))
                    waitFor(scope.resolve("native-second-release"), 1500);
                Thread.sleep(10);
            }
            boolean same = original.isAlive() && original.info().startInstant().orElseThrow().equals(born)
                && Long.parseLong(Files.readString(scope.resolve("desktop.pid")).trim()) == pid;
            boolean sameFifo = fifo.equals(fifoKey(audio));
            boolean requestRetained = Files.exists(audio.resolve("resume-request"), LinkOption.NOFOLLOW_LINKS);
            int attempts = AudioTrack.attempts.get(), active = AudioTrack.active.get();
            Path state = audio.resolve("state.json");
            if (Files.isRegularFile(state, LinkOption.NOFOLLOW_LINKS)) {
                try (var input = Files.newInputStream(state, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] publicState = input.readNBytes(513);
                    if (publicState.length > 512) throw new AssertionError("Owned audio state exceeded fixture bound");
                    Files.write(scope.resolve("before-close-state.json"), publicState);
                }
            }
            write(scope.resolve("desktop.release"), "release\n");
            owner.join(3000);
            write(scope.resolve("result.json"), "{\"attempts\":" + attempts + ",\"active\":" + active
                + ",\"maximum_active\":" + AudioTrack.maximum.get() + ",\"same_desktop\":" + same
                + ",\"same_fifo\":" + sameFifo + ",\"desktop_starts\":" + session.starts
                + ",\"supervisor_present\":" + session.command.contains(OmarchySessionBridge.GUEST + "/audio_services.py")
                + ",\"request_retained\":" + requestRetained + ",\"mic_bindings\":" + DesktopSessionService.bindings
                + ",\"permission_checks\":" + Context.permissionChecks + ",\"microphone_creations\":" + AudioRecord.creations
                + ",\"finished\":" + !owner.isAlive() + ",\"native_after_exit\":" + AudioTrack.active.get()
                + ",\"desktop_exit\":" + (result.get() == null ? -1 : result.get().exitCode)
                + ",\"launch_failed\":" + (failure.get() != null) + "}\n");
        } finally {
            write(scope.resolve("native-second-release"), "release\n");
            write(scope.resolve("desktop.release"), "release\n");
            launch.close(); owner.join(3000);
            if (owner.isAlive()) throw new AssertionError("Owned launcher did not retire");
        }
    }
    static void standalone(Context context, Path scope, Path audio) throws Exception {
        DesktopAudioPlayer player = DesktopAudioPlayer.start(context, audio, TOKEN);
        try {
            write(scope.resolve("fixture.ready"), "{\"audio\":\"o12345678/audio\"}\n");
            waitFor(scope.resolve("driver-requested"), 3000); Thread.sleep(250);
            write(scope.resolve("result.json"), "{\"request_retained\":"
                + Files.exists(audio.resolve("resume-request"), LinkOption.NOFOLLOW_LINKS)
                + ",\"attempts\":" + AudioTrack.attempts.get()
                + ",\"abandon_before_close\":" + AudioManager.abandons + "}\n");
        } finally { player.close(); }
    }
    private AudioRetryLaunchCase() { }
}
