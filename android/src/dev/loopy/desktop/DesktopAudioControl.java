package dev.loopy.desktop;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.Arrays;

/** One explicit resume request belongs to the current private audio session. */
final class DesktopAudioControl {
    static boolean consume(Path directory, String token) {
        if (token == null || !token.matches("[A-Za-z0-9-]{1,64}")) return false;
        try {
            Path real = privateDirectory(directory);
            UserPrincipal owner = Files.getOwner(real, LinkOption.NOFOLLOW_LINKS);
            byte[] expected = (token + "\n").getBytes(StandardCharsets.US_ASCII);
            if (!Arrays.equals(readOwned(real.resolve("session"), owner, 65), expected)) return false;
            Path request = real.resolve("resume-request");
            BasicFileAttributes before = Files.readAttributes(request, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!Arrays.equals(readOwned(request, owner, 65), expected)) return false;
            BasicFileAttributes after = Files.readAttributes(request, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!after.isRegularFile() || (before.fileKey() != null && !before.fileKey().equals(after.fileKey()))) return false;
            Files.delete(request);
            return true;
        } catch (IOException | SecurityException invalid) { return false; }
    }

    static void publish(Path directory, String state) {
        if (!"ready".equals(state) && !"unavailable".equals(state) && !"closed".equals(state)) return;
        Path temporary = null;
        try {
            Path real = privateDirectory(directory);
            UserPrincipal owner = Files.getOwner(real, LinkOption.NOFOLLOW_LINKS);
            byte[] session = readOwned(real.resolve("session"), owner, 65);
            if (!new String(session, StandardCharsets.US_ASCII).matches("[A-Za-z0-9-]{1,64}\n")) return;
            Path destination = real.resolve("android-state.json");
            if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) readOwned(destination, owner, 64);
            temporary = Files.createTempFile(real, ".android-state-", ".new",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.write(temporary, ("{\"state\":\"" + state + "\"}\n").getBytes(StandardCharsets.US_ASCII));
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            temporary = null;
        } catch (IOException | SecurityException unavailable) { /* Audio state must not stop the desktop. */ }
        finally {
            if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException | SecurityException ignored) { }
        }
    }

    private static Path privateDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS)
                    .equals(PosixFilePermissions.fromString("rwx------")))
            throw new IOException("Private current-session audio directory required");
        return directory.toRealPath();
    }

    private static byte[] readOwned(Path path, UserPrincipal owner, int limit) throws IOException {
        BasicFileAttributes info = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!info.isRegularFile() || info.size() > limit || !Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).equals(owner)
                || !Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
                    .equals(PosixFilePermissions.fromString("rw-------")))
            throw new IOException("Private bounded audio file required");
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = new byte[limit + 1]; int count = 0, read;
            while (count < bytes.length && (read = input.read(bytes, count, bytes.length - count)) != -1) count += read;
            if (count > limit) throw new IOException("Audio file byte budget");
            return Arrays.copyOf(bytes, count);
        }
    }

    private DesktopAudioControl() { }
}
