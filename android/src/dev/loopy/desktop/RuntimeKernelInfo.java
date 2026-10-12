package dev.loopy.desktop;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructUtsname;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;

/** Expose actual uname fields when Android hides the proc/version leaf from apps.
 * The real proc tree stays bound; this is neither a proc mount nor a permission grant.
 */
final class RuntimeKernelInfo {
    static synchronized Path prepare(Context context) throws IOException {
        try {
            Os.stat("/proc/version");
            return null;
        } catch (ErrnoException restricted) {
            if (restricted.errno != OsConstants.EACCES && restricted.errno != OsConstants.ENOENT)
                throw new IOException("Cannot inspect native kernel version", restricted);
        }
        try { Os.stat("/proc/self/status"); }
        catch (ErrnoException missing) { throw new IOException("Native process information is unavailable", missing); }
        StructUtsname kernel = Os.uname();
        if (!"Linux".equals(kernel.sysname)) throw new IOException("Linux kernel required");
        String content = "Linux version " + field(kernel.release) + " (Android uname projection) " + field(kernel.version) + "\n";
        Path files = context.getFilesDir().toPath();
        if (!Files.isDirectory(files, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Owned runtime directory required");
        Path target = files.resolve(".arch-kernel-version");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Kernel projection cannot follow links");
            if (Files.size(target) <= 2048 && TextFiles.readString(target).equals(content)) return target;
        }
        Path temporary = Files.createTempFile(files, ".arch-kernel-version-", ".tmp");
        try {
            Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"));
            TextFiles.writeString(temporary, content);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
        return target;
    }

    private static String field(String value) throws IOException {
        if (value == null || value.isEmpty() || value.length() > 512 || value.chars().anyMatch(c -> c < 32 || c == 127))
            throw new IOException("Bounded single-line kernel information required");
        return value;
    }

    private RuntimeKernelInfo() { }
}
