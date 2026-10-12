package dev.loopy.desktop;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Exercises actual versioned install, cleanup and preservation with the real codec. */
public final class ArchInstallerTests {
    public static void main(String[] args) throws Exception {
        Class<?> installer, specClass;
        try {
            installer = Class.forName("dev.loopy.desktop.ArchRootfsInstaller");
            specClass = Class.forName("dev.loopy.desktop.ArchRootfsInstaller$Spec");
        } catch (ClassNotFoundException missing) { throw new AssertionError("transactional Arch installer is missing", missing); }
        Path files = Path.of(args[2]); Files.createDirectories(files);
        Path sentinel = files.resolve("rootfs-existing/root/.zshrc"); Files.createDirectories(sentinel.getParent());
        Files.write(sentinel, "KEEP_USER_HOME".getBytes());
        int[] closes = {0};
        InputStream source = new FilterInputStream(Files.newInputStream(Path.of(args[1]))) {
            public int read(byte[] bytes, int offset, int length) throws IOException {
                int count = super.read(bytes, offset, length);
                if (args[0].equals("mid-interrupt") && count > 0) Thread.currentThread().interrupt();
                return count;
            }
            public void close() throws IOException {
                closes[0]++; super.close();
                if (args[0].equals("close")) throw new IOException("fixture source close failed");
            }
        };
        Object spec = specClass.getConstructor(String.class, long.class, long.class, int.class)
            .newInstance(args[3], Long.parseLong(args[4]), Long.parseLong(args[5]), Integer.parseInt(args[6]));
        Path finalRoot = files.resolve("omarchy-rootfs-" + args[3]);
        if (args[0].equals("incomplete")) { Files.createDirectories(finalRoot); Files.write(finalRoot.resolve("keep"), new byte[]{42}); }
        if (args[0].equals("interrupt")) Thread.currentThread().interrupt();
        boolean reject = !args[0].equals("accept") && !args[0].equals("reuse");
        try {
            Path installed = (Path)installer.getMethod("install", Path.class, InputStream.class, specClass).invoke(null, files, source, spec);
            if (reject) throw new AssertionError("invalid installation was published");
            if (!Files.isSameFile(installed, finalRoot)) throw new AssertionError("installer returned another version");
            if (!Files.isRegularFile(installed.resolve(".loopy-ready"))
                    || !new String(Files.readAllBytes(installed.resolve("usr/bin/tool"))).equals("PUBLIC_TOOL"))
                throw new AssertionError("installed bytes or readiness marker missing");
            if (args[0].equals("reuse")) {
                Path known = (Path)installer.getMethod("installedVersion", Path.class, specClass).invoke(null, files, spec);
                if (!Files.isSameFile(known, installed)) throw new AssertionError("read-only installed version query differs");
                InputStream unreadable = new InputStream() { public int read() throws IOException { throw new IOException("must not reread cache"); } };
                Path reused = (Path)installer.getMethod("install", Path.class, InputStream.class, specClass).invoke(null, files, unreadable, spec);
                if (!installed.equals(reused)) throw new AssertionError("cached rootfs not reused");
            }
        } catch (InvocationTargetException failure) {
            if (!reject || !(failure.getCause() instanceof IOException)) throw failure;
            if ((args[0].equals("interrupt") || args[0].equals("mid-interrupt"))
                    && !(failure.getCause() instanceof java.io.InterruptedIOException))
                throw new AssertionError("interruption was not reported as cancellation");
            if (!args[0].equals("incomplete") && Files.exists(finalRoot)) throw new AssertionError("failed rootfs published");
            if (args[0].equals("incomplete") && Files.readAllBytes(finalRoot.resolve("keep"))[0] != 42)
                throw new AssertionError("existing incomplete rootfs changed");
        }
        if (!new String(Files.readAllBytes(sentinel)).equals("KEEP_USER_HOME")) throw new AssertionError("old HOME changed");
        try (java.util.stream.Stream<Path> children = Files.list(files)) {
            if (children.anyMatch(path -> path.getFileName().toString().startsWith("omarchy-staging-")))
                throw new AssertionError("failed or completed staging was left behind");
        }
        if (closes[0] != 1) throw new AssertionError("source not closed exactly once");
        System.out.println("PASS Arch install " + args[0]);
    }
}
