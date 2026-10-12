import dev.loopy.desktop.TarArchive;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/** Verify our extractor against the exact rootfs packaged into the APK. */
public final class RootfsSmoke {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("loopy-real-rootfs-");
        try (InputStream stream = new GZIPInputStream(Files.newInputStream(Paths.get(args[0])))) {
            if (args.length == 2 && "--desktop".equals(args[1]))
                TarArchive.extract(stream, root, TarArchive.VERIFIED_ROOTFS_LIMIT_BYTES);
            else TarArchive.extract(stream, root);
        }
        String version = new String(Files.readAllBytes(root.resolve("etc/alpine-release")), StandardCharsets.UTF_8).trim();
        if (!version.equals("3.22.6")) throw new AssertionError("release file not extracted");
        byte[] elf = Files.readAllBytes(root.resolve("bin/sh"));
        if (elf.length < 64 || elf[0] != 127 || elf[1] != 'E' || elf[18] != (byte) 183 || elf[19] != 0) {
            throw new AssertionError("guest shell link or AArch64 ELF lost during extraction");
        }
        System.out.println("PASS real rootfs extraction: Alpine " + version + ", AArch64 shell; " + root);
    }
}
