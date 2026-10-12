package dev.loopy.desktop;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Exercises the two production boundaries together, using public fixtures only. */
public final class ZstdTarTests {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[1]);
        ArchTarArchive.Result result;
        try (InputStream source = Files.newInputStream(Path.of(args[0]));
             InputStream decoded = new ZstdInputStream(source, 1024 * 1024)) {
            result = ArchTarArchive.extract(decoded, root, 1024 * 1024, 100);
        }
        byte[] expected = "LOOPY_ARCH_FIXTURE".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (result.entries != 3 || result.materializedBytes != 36
                || !Arrays.equals(Files.readAllBytes(root.resolve(args[2])), expected)
                || !Arrays.equals(Files.readAllBytes(root.resolve("usr/bin/hard")), expected)
                || !Arrays.equals(Files.readAllBytes(root.resolve("usr/bin/alias")), expected)
                || !Files.isSymbolicLink(root.resolve("usr/bin/alias"))
                || Files.isSymbolicLink(root.resolve("usr/bin/hard")))
            throw new AssertionError("native decoder to PAX boundary dropped a file, link or budget");
        System.out.println("PASS actual Zstd PAX extraction");
    }
}
