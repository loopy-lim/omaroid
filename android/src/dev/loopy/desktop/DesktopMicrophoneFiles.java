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

/** Bounded control records only; PCM belongs exclusively to a transient FIFO. */
final class DesktopMicrophoneFiles {
    final Path directory;
    final String token;
    private final UserPrincipal owner;

    DesktopMicrophoneFiles(Path directory, String token) throws IOException {
        if (token == null || !token.matches("[A-Za-z0-9-]{1,64}")) throw new IOException("Current microphone session required");
        requireDirectory(directory);
        this.directory = directory.toRealPath(); this.token = token;
        owner = Files.getOwner(this.directory, LinkOption.NOFOLLOW_LINKS);
        current();
    }
    Path activation(String activation) throws IOException {
        current();
        Path owned = activationPath(activation);
        Files.createDirectory(owned, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        return owned.resolve("input.pcm");
    }
    Path activationPath(String activation) throws IOException {
        if (activation == null || !activation.matches("[0-9a-f]{32}")) throw new IOException("Owned microphone activation required");
        return directory.resolve("mic-" + activation);
    }
    void publish(String action, String activation) throws IOException {
        if (!"start".equals(action) && !"stop".equals(action)) throw new IOException("Typed microphone action required");
        current();
        Path owned = activationPath(activation); requireDirectory(owned);
        if (!Files.getOwner(owned, LinkOption.NOFOLLOW_LINKS).equals(owner)) throw new IOException("Owned activation required");
        Path target = directory.resolve("microphone-request.json");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) readOwned(target, 512);
        Path temporary = Files.createTempFile(directory, ".microphone-request-", ".new",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            String json = "{\"action\":\"" + action + "\",\"session\":\"" + token
                + "\",\"activation\":\"" + activation + "\"}\n";
            Files.write(temporary, json.getBytes(StandardCharsets.US_ASCII));
            current();
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    String state() throws IOException {
        current();
        return new String(readOwned(directory.resolve("microphone-state.json"), 512), StandardCharsets.UTF_8);
    }
    long stateAgeMillis() throws IOException {
        current();
        return System.currentTimeMillis() - Files.getLastModifiedTime(directory.resolve("microphone-state.json"), LinkOption.NOFOLLOW_LINKS).toMillis();
    }
    void current() throws IOException {
        requireDirectory(directory);
        if (!Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS).equals(owner)
                || !Arrays.equals(readOwned(directory.resolve("session"), 65), (token + "\n").getBytes(StandardCharsets.US_ASCII)))
            throw new IOException("Stale microphone session");
    }
    private static void requireDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rwx------")))
            throw new IOException("Private microphone directory required");
    }
    private byte[] readOwned(Path path, int limit) throws IOException {
        BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.size() > limit || !Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).equals(owner)
                || !Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rw-------")))
            throw new IOException("Private bounded microphone file required");
        byte[] bytes = new byte[limit + 1]; int count = 0, read;
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            while (count < bytes.length && (read = input.read(bytes, count, bytes.length - count)) != -1) count += read;
        }
        BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (count > limit || !after.isRegularFile() || (before.fileKey() != null && !before.fileKey().equals(after.fileKey())))
            throw new IOException("Microphone file changed or exceeded budget");
        return Arrays.copyOf(bytes, count);
    }
}
