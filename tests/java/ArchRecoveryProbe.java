package dev.loopy.desktop;

import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Real child-process death and file-lock probe; never used by the product. */
public final class ArchRecoveryProbe {
    public static void main(String[] args) throws Exception {
        String mode = args[0]; Path archive = Path.of(args[1]), files = Path.of(args[2]);
        ArchRootfsInstaller.Spec spec = new ArchRootfsInstaller.Spec(args[3], Files.size(archive), 11, 1);
        InputStream source = Files.newInputStream(archive);
        if (mode.equals("kill") || mode.equals("hold")) source = new FilterInputStream(source) {
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                Files.write(files.resolve("public-worker-reading"), new byte[]{1});
                if (mode.equals("kill")) Runtime.getRuntime().halt(77);
                try { while (true) Thread.sleep(1000); }
                catch (InterruptedException stopped) { throw new IOException(stopped); }
            }
        };
        Path installed = ArchRootfsInstaller.install(files, source, spec);
        if (!Files.readString(installed.resolve("usr/bin/tool")).equals("PUBLIC_TOOL"))
            throw new AssertionError("installed public bytes differ");
        System.out.println("PASS actual recovery install");
    }
}
