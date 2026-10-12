package dev.loopy.desktop;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/** Audio configuration belongs to this private session, outside the user's HOME. */
final class DesktopAudioFiles {
    static Path prepare(Path runtime, String guestRuntime, String token) throws IOException {
        if (!guestRuntime.matches("/run/loopy/o[0-9a-f]{8}")) throw new IOException("Owned short session path required");
        if (token == null || !token.matches("[A-Za-z0-9-]{1,64}")) throw new IOException("Current audio session token required");
        if (!Files.isDirectory(runtime, LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(runtime).equals(PosixFilePermissions.fromString("rwx------")))
            throw new IOException("Private audio parent required");
        Path audio = privateDirectory(runtime.resolve("audio"));
        Path config = privateDirectory(audio.resolve("config"));
        Path pipewire = privateDirectory(config.resolve("pipewire"));
        Path fragments = privateDirectory(pipewire.resolve("pipewire.conf.d"));
        privateDirectory(audio.resolve("state")); privateDirectory(audio.resolve("cache"));
        write(audio.resolve("session"), token + "\n");
        write(fragments.resolve("10-owned-access.conf"),
            "module.access.args = { access.socket = { pipewire-0 = unrestricted pipewire-0-manager = unrestricted } }\n");
        write(fragments.resolve("20-android-output.conf"),
            "context.modules = [ { name = libpipewire-module-pipe-tunnel args = { tunnel.mode = sink "
            + "pipe.filename = \"" + guestRuntime + "/audio/audio.pcm\" audio.format = S16LE audio.rate = 48000 "
            + "audio.channels = 2 audio.position = [ FL FR ] stream.props = { node.name = loopy_android_sink "
            + "node.description = \"Android audio output\" node.latency = 1024/48000 } } } ]\n");
        return audio;
    }

    private static Path privateDirectory(Path path) throws IOException {
        return Files.createDirectory(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }
    private static void write(Path path, String text) throws IOException {
        Files.write(path, text.getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.CREATE_NEW);
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
    }
    private DesktopAudioFiles() { }
}
