package dev.loopy.desktop;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;

/** Runs on the host JVM; no Android runtime or device is required. */
public final class HomeDirectoryTest {
    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory("loopy-home-test-");
        try {
        Path files = Files.createDirectory(work.resolve("files"));
        Path first = Files.createDirectories(work.resolve("first/root/.config/sway"));
        Files.write(first.resolve("config"),"template-one".getBytes(StandardCharsets.UTF_8));
        Files.createSymbolicLink(work.resolve("first/root/Shared"),work.resolve("outside"));
        Path home = HomeDirectory.initialize(files,work.resolve("first"));
        require(Files.readAllBytes(home.resolve(".config/sway/config")).length == 12,"first templates copied");
        require(!Files.exists(home.resolve("Shared"),java.nio.file.LinkOption.NOFOLLOW_LINKS),"symlink not copied");
        Files.write(home.resolve(".config/sway/config"),"user-settings".getBytes(StandardCharsets.UTF_8));
        Files.write(home.resolve("unsaved-note.txt"),"saved work".getBytes(StandardCharsets.UTF_8));
        Path second = Files.createDirectories(work.resolve("second/root/.config/sway"));
        Files.write(second.resolve("config"),"new-bundle".getBytes(StandardCharsets.UTF_8));
        require(HomeDirectory.initialize(files,work.resolve("second")).equals(home),"same HOME on update");
        require(new String(Files.readAllBytes(home.resolve(".config/sway/config")),StandardCharsets.UTF_8)
            .equals("user-settings"),"bundle upgrade overwrote user config");
        require(Files.exists(home.resolve("unsaved-note.txt")),"bundle upgrade lost user files");
        Path rejected = Files.createDirectory(work.resolve("rejected"));
        Path oversized = Files.createDirectories(work.resolve("oversized/root"));
        try (java.nio.channels.SeekableByteChannel file = Files.newByteChannel(oversized.resolve("large"),
                StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
            file.position(16L*1024*1024); file.write(java.nio.ByteBuffer.wrap(new byte[]{1}));
        }
        boolean failed = false;
        try { HomeDirectory.initialize(rejected,work.resolve("oversized")); }
        catch (java.io.IOException expected) { failed = true; }
        require(failed && !Files.exists(rejected.resolve("linux-home")),"oversized partial HOME published");
        try (java.util.stream.Stream<Path> entries = Files.list(rejected)) {
            require(entries.count()==0,"failed bootstrap left temporary files");
        }
        System.out.println("HomeDirectory: first initialization, update preservation, symlink skip, bounded rollback PASS");
        } finally {
            try (java.util.stream.Stream<Path> entries = Files.walk(work)) {
                for (Path path : (Iterable<Path>) entries.sorted(java.util.Comparator.reverseOrder())::iterator) Files.delete(path);
            }
        }
    }
    private static void require(boolean value,String message) { if (!value) throw new AssertionError(message); }
}
