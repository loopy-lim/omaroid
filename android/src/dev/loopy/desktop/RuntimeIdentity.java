package dev.loopy.desktop;

import android.content.Context;
import android.system.Os;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/** Project the real app UID/GID into libc account lookup without changing kernel identity or the image. */
final class RuntimeIdentity {
    static final class Tables {
        final Path passwd, group;
        Tables(Path passwd, Path group) { this.passwd = passwd; this.group = group; }
    }
    private static final int LIMIT = 1024 * 1024;
    private RuntimeIdentity() { }

    static synchronized Tables prepare(Context context, Path root) throws IOException {
        int uid = Os.getuid(), gid = Os.getgid();
        if (uid < 10000 || gid < 0) throw new IOException("Ordinary Android app identity required");
        String name = "loopy" + uid;
        byte[] passwd = project(root.resolve("etc/passwd"), uid, 7,
            name + ":x:" + uid + ":" + gid + ":Loopy Desktop:/root:/usr/bin/zsh\n");
        byte[] group = project(root.resolve("etc/group"), gid, 4, name + ":x:" + gid + ":\n");
        Path directory = context.getFilesDir().toPath().resolve(".arch-identity-" + root.getFileName());
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Runtime identity directory is not owned storage");
        } else Files.createDirectory(directory);
        return new Tables(write(directory.resolve("passwd"), passwd), write(directory.resolve("group"), group));
    }

    private static byte[] project(Path source, int id, int fields, String record) throws IOException {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) || Files.size(source) > LIMIT)
            throw new IOException("Bounded regular image account table required");
        byte[] bytes = Files.readAllBytes(source);
        if (bytes.length > LIMIT) throw new IOException("Image account table grew beyond limit");
        String table = new String(bytes, StandardCharsets.UTF_8);
        if (table.indexOf('\0') >= 0) throw new IOException("Invalid image account table");
        for (String line : table.split("\n")) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] values = line.split(":", -1);
            if (values.length != fields) throw new IOException("Malformed image account record");
            if (values[2].equals(Integer.toString(id))) return bytes; // Preserve an existing real account.
        }
        return (table + (table.isEmpty() || table.endsWith("\n") ? "" : "\n") + record).getBytes(StandardCharsets.UTF_8);
    }

    private static Path write(Path target, byte[] bytes) throws IOException {
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Runtime account table cannot follow links");
            if (Files.size(target) <= LIMIT && Arrays.equals(Files.readAllBytes(target), bytes)) return target;
        }
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName() + "-", ".tmp");
        try {
            Files.write(temporary, bytes);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
        return target;
    }
}
